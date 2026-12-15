package com.pharmassist.backend.auth;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/**
 * Server time rules. All authentication timestamps are UTC {@code DATETIME(6)} values taken from the
 * application's clock, never from the client.
 */
final class AuthTime {

	/** NFR-3.5: 30 minutes since the last server-accepted qualifying activity. */
	static final Duration IDLE_TIMEOUT = Duration.ofMinutes(30);

	private AuthTime() {
	}

	/** Valid only while less than 30 minutes have passed: 29:59.999999 is valid, 30:00 is expired. */
	static boolean withinIdleDeadline(Instant lastActivity, Instant now) {
		return lastActivity.isAfter(idleCutoff(now));
	}

	/** Activity must be strictly after this instant for the session to be valid. */
	static Instant idleCutoff(Instant now) {
		return micros(now).minus(IDLE_TIMEOUT);
	}

	static Instant micros(Instant instant) {
		return instant.truncatedTo(ChronoUnit.MICROS);
	}

	static LocalDateTime toDb(Instant instant) {
		return LocalDateTime.ofInstant(micros(instant), ZoneOffset.UTC);
	}

	static Instant fromDb(LocalDateTime value) {
		return value.toInstant(ZoneOffset.UTC);
	}
}
