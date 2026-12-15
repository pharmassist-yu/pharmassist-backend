package com.pharmassist.backend.auth;

import java.time.Duration;

/**
 * Persistent limits in {@code auth_rate_limit} (docs/authentication.md §3). Each scope allows
 * {@link #maxAttempts} counted attempts per 15-minute window; reaching it blocks the subject for 15 minutes.
 * Blocks are temporary only; there is no permanent lockout.
 */
enum RateLimitScope {

	/** Five failed logins per normalized email; a successful login resets the count. */
	LOGIN_ACCOUNT(5),
	/** Failed logins per client IP across all accounts; a success releases its own attempt. */
	LOGIN_IP(20),
	/** Every registration attempt per client IP, successful or not, because 409 can reveal existing emails. */
	REGISTER_IP(10),
	/**
	 * New anonymous web sessions per client IP, created only by {@code GET /csrf} without a session. Each one is
	 * a {@code spring_session} row until it expires, so its creation is counted; reusing a session is not.
	 */
	ANONYMOUS_SESSION_IP(30);

	static final Duration WINDOW = Duration.ofMinutes(15);
	static final Duration BLOCK = Duration.ofMinutes(15);

	final int maxAttempts;

	RateLimitScope(int maxAttempts) {
		this.maxAttempts = maxAttempts;
	}
}
