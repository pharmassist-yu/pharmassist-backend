package com.pharmassist.backend.auth;

import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import com.pharmassist.backend.auth.UserAccountRepository.Account;

/**
 * Registration and credential verification (docs/authentication.md §3, §5). Rate limits are applied before
 * any Argon2id work; unknown accounts are verified against a dummy hash so that unknown email, wrong password
 * and inactive account take comparable time and answer with the same error.
 */
@Service
class AuthService {

	private final UserAccountRepository accounts;
	private final AuthRateLimiter limiter;
	private final PasswordPolicy passwordPolicy;
	private final PasswordEncoder passwordEncoder;
	private final String unknownAccountHash;

	AuthService(UserAccountRepository accounts, AuthRateLimiter limiter, PasswordPolicy passwordPolicy,
			PasswordEncoder passwordEncoder) {
		this.accounts = accounts;
		this.limiter = limiter;
		this.passwordPolicy = passwordPolicy;
		this.passwordEncoder = passwordEncoder;
		this.unknownAccountHash = passwordEncoder.encode(UUID.randomUUID().toString() + UUID.randomUUID());
	}

	/** Creates an active PATIENT account. No session is created. */
	void register(AccountInput.Registration registration, String clientIp) {
		if (passwordPolicy.isBlocked(registration.password(), registration.email())) {
			throw new AuthException(AuthError.PASSWORD_TOO_COMMON, "password");
		}
		limiter.acquire(RateLimitScope.REGISTER_IP, clientIp);
		// Hash before the uniqueness check, so an existing email does not answer measurably faster.
		String hash = passwordEncoder.encode(registration.password());
		try {
			accounts.insertPatient(registration.email(), registration.fullName(), hash);
		}
		catch (DuplicateKeyException existing) {
			throw new AuthException(AuthError.REGISTRATION_CONFLICT);
		}
	}

	/** Returns the active account for valid credentials; every failure is the same {@code INVALID_CREDENTIALS}. */
	Account authenticate(AccountInput.Login login, String clientIp) {
		limiter.acquire(RateLimitScope.LOGIN_IP, clientIp);
		limiter.acquire(RateLimitScope.LOGIN_ACCOUNT, login.email());
		boolean plausible = AccountInput.isValidEmail(login.email())
				&& AccountInput.codePoints(login.password()) <= AccountInput.PASSWORD_MAX_CODE_POINTS;
		Optional<Account> account = plausible ? accounts.findByEmail(login.email()) : Optional.empty();
		boolean matches = passwordEncoder.matches(login.password(),
				account.map(Account::passwordHash).orElse(unknownAccountHash));
		if (account.isEmpty() || !matches || !account.get().active()) {
			limiter.recordFailure(RateLimitScope.LOGIN_IP, clientIp);
			limiter.recordFailure(RateLimitScope.LOGIN_ACCOUNT, login.email());
			throw new AuthException(AuthError.INVALID_CREDENTIALS);
		}
		limiter.recordLoginSuccess(login.email(), clientIp);
		return account.get();
	}
}
