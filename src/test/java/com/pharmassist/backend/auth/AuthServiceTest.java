package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.pharmassist.backend.auth.UserAccountRepository.Account;

/** SCRUM-132: registration and login rules with the storage mocked. */
class AuthServiceTest {

	private static final String IP = "203.0.113.7";
	private static final String EMAIL = "patient@example.com";
	private static final String PASSWORD = "mavi bisiklet ve kırmızı kapı";

	private UserAccountRepository accounts;
	private AuthRateLimiter limiter;
	private PasswordEncoder encoder;
	private AuthService service;

	@BeforeEach
	void setUp() {
		accounts = mock(UserAccountRepository.class);
		limiter = mock(AuthRateLimiter.class);
		encoder = mock(PasswordEncoder.class);
		when(encoder.encode(anyString())).thenReturn("$argon2id$encoded");
		service = new AuthService(accounts, limiter, new PasswordPolicy(), encoder);
	}

	@Test
	void registrationRateLimitsBeforeHashingAndInsertsAPatient() {
		service.register(new AccountInput.Registration("Test User", EMAIL, PASSWORD), IP);
		InOrder order = inOrder(limiter, encoder, accounts);
		order.verify(limiter).acquire(RateLimitScope.REGISTER_IP, IP);
		order.verify(encoder).encode(PASSWORD);
		order.verify(accounts).insertPatient(EMAIL, "Test User", "$argon2id$encoded");
	}

	@Test
	void aBlockedRegistrationComputesNoHash() {
		doThrow(AuthException.rateLimited(60)).when(limiter).acquire(RateLimitScope.REGISTER_IP, IP);
		assertThatThrownBy(() -> service.register(new AccountInput.Registration("Test User", EMAIL, PASSWORD), IP))
				.isInstanceOfSatisfying(AuthException.class, failure -> assertThat(failure.error).isEqualTo(AuthError.RATE_LIMITED));
		verify(encoder, never()).encode(PASSWORD);
		verify(accounts, never()).insertPatient(anyString(), anyString(), anyString());
	}

	@Test
	void aDuplicateEmailIsAGenericConflict() {
		doThrow(new DuplicateKeyException("Duplicate entry '" + EMAIL + "'")).when(accounts)
				.insertPatient(eq(EMAIL), anyString(), anyString());
		assertThatThrownBy(() -> service.register(new AccountInput.Registration("Test User", EMAIL, PASSWORD), IP))
				.isInstanceOfSatisfying(AuthException.class, failure -> {
					assertThat(failure.error).isEqualTo(AuthError.REGISTRATION_CONFLICT);
					assertThat(failure.getMessage()).doesNotContain(EMAIL);
				});
	}

	@Test
	void aBlocklistedPasswordIsRejectedBeforeAnyStorageOrHashing() {
		assertThatThrownBy(() -> service.register(new AccountInput.Registration("Test User", EMAIL,
				"passwordpassword"), IP)).isInstanceOfSatisfying(AuthException.class,
						failure -> assertThat(failure.error).isEqualTo(AuthError.PASSWORD_TOO_COMMON));
		verify(encoder, never()).encode("passwordpassword");
	}

	@Test
	void successfulLoginResetsTheAccountLimit() {
		Account account = new Account(7, EMAIL, "Test User", "$argon2id$stored", "PATIENT", true);
		when(accounts.findByEmail(EMAIL)).thenReturn(Optional.of(account));
		when(encoder.matches(PASSWORD, "$argon2id$stored")).thenReturn(true);
		assertThat(service.authenticate(new AccountInput.Login(EMAIL, PASSWORD), IP)).isEqualTo(account);
		InOrder order = inOrder(limiter, encoder);
		order.verify(limiter).acquire(RateLimitScope.LOGIN_IP, IP);
		order.verify(limiter).acquire(RateLimitScope.LOGIN_ACCOUNT, EMAIL);
		order.verify(encoder).matches(PASSWORD, "$argon2id$stored");
		order.verify(limiter).recordLoginSuccess(EMAIL, IP);
	}

	@Test
	void unknownEmailWrongPasswordAndInactiveAccountFailIdenticallyAfterHashing() {
		Account inactive = new Account(8, "inactive@example.com", "Old User", "$argon2id$inactive", "PATIENT", false);
		Account active = new Account(9, EMAIL, "Test User", "$argon2id$stored", "PATIENT", true);
		when(accounts.findByEmail("inactive@example.com")).thenReturn(Optional.of(inactive));
		when(accounts.findByEmail(EMAIL)).thenReturn(Optional.of(active));
		when(encoder.matches(PASSWORD, "$argon2id$inactive")).thenReturn(true);
		when(encoder.matches("wrong password value", "$argon2id$stored")).thenReturn(false);

		AuthException unknown = loginFailure("nobody@example.com", PASSWORD);
		AuthException wrong = loginFailure(EMAIL, "wrong password value");
		AuthException closed = loginFailure("inactive@example.com", PASSWORD);
		for (AuthException failure : new AuthException[] { unknown, wrong, closed }) {
			assertThat(failure.error).isEqualTo(AuthError.INVALID_CREDENTIALS);
		}
		// The unknown account was verified against the dummy hash, so it also paid the Argon2id cost.
		verify(encoder).matches(eq(PASSWORD), eq(dummyHash()));
		verify(limiter).recordFailure(RateLimitScope.LOGIN_ACCOUNT, "nobody@example.com");
		verify(limiter).recordFailure(RateLimitScope.LOGIN_ACCOUNT, EMAIL);
		verify(limiter).recordFailure(RateLimitScope.LOGIN_ACCOUNT, "inactive@example.com");
		verify(limiter, never()).recordLoginSuccess(anyString(), anyString());
	}

	@Test
	void aBlockedLoginComputesNoHash() {
		doThrow(AuthException.rateLimited(900)).when(limiter).acquire(RateLimitScope.LOGIN_ACCOUNT, EMAIL);
		assertThat(loginFailure(EMAIL, PASSWORD).error).isEqualTo(AuthError.RATE_LIMITED);
		verify(encoder, never()).matches(anyString(), anyString());
		verify(accounts, never()).findByEmail(anyString());
	}

	@Test
	void anOverlongPasswordIsCheckedAgainstTheDummyHashOnly() {
		when(accounts.findByEmail(EMAIL)).thenReturn(Optional.of(new Account(9, EMAIL, "Test User",
				"$argon2id$stored", "PATIENT", true)));
		String overlong = "x".repeat(129);
		assertThat(loginFailure(EMAIL, overlong).error).isEqualTo(AuthError.INVALID_CREDENTIALS);
		verify(encoder).matches(overlong, dummyHash());
		verify(encoder, never()).matches(overlong, "$argon2id$stored");
	}

	private AuthException loginFailure(String email, String password) {
		try {
			service.authenticate(new AccountInput.Login(email, password), IP);
		}
		catch (AuthException failure) {
			return failure;
		}
		throw new AssertionError("login unexpectedly succeeded");
	}

	private String dummyHash() {
		// The constructor encodes one random value; the mock returned this for it.
		return "$argon2id$encoded";
	}
}
