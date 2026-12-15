package com.pharmassist.backend.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.pharmassist.backend.auth.AuthRateLimitRepository.State;

/**
 * Persistent account and IP limits, applied before any password hash is computed.
 *
 * <p>An attempt is counted when it is admitted ({@link #acquire}), under a row lock, so concurrent requests
 * cannot pass the limit together. A failure starts the 15-minute block once the window's attempts are used up;
 * a successful login resets the account count and gives back its IP attempt.
 */
@Service
class AuthRateLimiter {

	private static final int LOCK_ATTEMPTS = 3;

	private final AuthRateLimitRepository repository;
	private final RateLimitSubjectHasher hasher;
	private final Clock clock;
	private final TransactionTemplate transaction;

	AuthRateLimiter(AuthRateLimitRepository repository, RateLimitSubjectHasher hasher, Clock clock,
			PlatformTransactionManager transactionManager) {
		this.repository = repository;
		this.hasher = hasher;
		this.clock = clock;
		this.transaction = new TransactionTemplate(transactionManager);
	}

	/**
	 * Counts one attempt, or throws {@code RATE_LIMITED} with retry guidance without counting it. A block started
	 * here is committed before the exception is thrown. Concurrent first inserts of one row can deadlock in
	 * InnoDB, so a lock failure is retried a few times.
	 */
	void acquire(RateLimitScope scope, String subject) {
		byte[] hash = hasher.hash(scope, subject);
		for (int attempt = 1;; attempt++) {
			try {
				Step step = transaction.execute(status -> {
					Instant now = AuthTime.micros(clock.instant());
					Step admitted = admit(scope, repository.lock(scope, hash, now), now);
					if (admitted.changed()) {
						repository.save(scope, hash, admitted.state());
					}
					return admitted;
				});
				if (!step.admitted()) {
					throw AuthException.rateLimited(
							secondsUntil(AuthTime.micros(clock.instant()), step.state().blockedUntil()));
				}
				return;
			}
			catch (PessimisticLockingFailureException contention) {
				if (attempt == LOCK_ATTEMPTS) {
					throw contention;
				}
			}
		}
	}

	@Transactional
	void recordFailure(RateLimitScope scope, String subject) {
		Instant now = AuthTime.micros(clock.instant());
		repository.blockIfExhausted(scope, hasher.hash(scope, subject), now.plus(RateLimitScope.BLOCK));
	}

	@Transactional
	void recordLoginSuccess(String email, String clientIp) {
		repository.delete(RateLimitScope.LOGIN_ACCOUNT, hasher.hash(RateLimitScope.LOGIN_ACCOUNT, email));
		repository.release(RateLimitScope.LOGIN_IP, hasher.hash(RateLimitScope.LOGIN_IP, clientIp));
	}

	/** Expired, unblocked windows carry no information, so they are removed hourly. */
	@Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT1H")
	@Transactional
	public void deleteExpiredWindows() {
		Instant now = clock.instant();
		repository.deleteExpired(now.minus(RateLimitScope.WINDOW), now);
	}

	record Step(State state, boolean admitted, boolean changed) {
	}

	/** Pure admission rule, so the window and block boundaries are unit-testable. */
	static Step admit(RateLimitScope scope, State current, Instant now) {
		if (current.blockedUntil() != null && current.blockedUntil().isAfter(now)) {
			return new Step(current, false, false);
		}
		State state = current;
		if (current.blockedUntil() != null || !current.windowStartedAt().isAfter(now.minus(RateLimitScope.WINDOW))) {
			state = new State(now, 0, null);
		}
		if (state.attempts() >= scope.maxAttempts) {
			return new Step(new State(state.windowStartedAt(), state.attempts(), now.plus(RateLimitScope.BLOCK)), false,
					true);
		}
		return new Step(new State(state.windowStartedAt(), state.attempts() + 1, null), true, true);
	}

	static long secondsUntil(Instant now, Instant until) {
		Duration remaining = Duration.between(now, until);
		if (remaining.isNegative() || remaining.isZero()) {
			return 1;
		}
		return remaining.getSeconds()
				+ (remaining.getNano() == 0 ? 0 : 1);
	}
}
