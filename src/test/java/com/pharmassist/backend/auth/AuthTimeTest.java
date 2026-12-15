package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

/** NFR-3.5: the 30-minute server-side idle deadline at its exact boundary. */
class AuthTimeTest {

	private static final Instant NOW = Instant.parse("2026-12-15T10:30:00.123456Z");

	@Test
	void aSessionIs29Minutes59SecondsOldIsValid() {
		assertThat(AuthTime.withinIdleDeadline(NOW.minus(Duration.parse("PT29M59S")), NOW)).isTrue();
		assertThat(AuthTime.withinIdleDeadline(NOW.minus(Duration.ofMinutes(30)).plusNanos(1_000), NOW)).isTrue();
	}

	@Test
	void aSessionExactly30MinutesOldOrOlderIsExpired() {
		assertThat(AuthTime.withinIdleDeadline(NOW.minus(Duration.ofMinutes(30)), NOW)).isFalse();
		assertThat(AuthTime.withinIdleDeadline(NOW.minus(Duration.ofMinutes(31)), NOW)).isFalse();
	}

	@Test
	void databaseValuesAreUtcMicroseconds() {
		Instant precise = Instant.parse("2026-12-15T10:30:00.123456789Z");
		LocalDateTime stored = AuthTime.toDb(precise);
		assertThat(stored).isEqualTo(LocalDateTime.parse("2026-12-15T10:30:00.123456"));
		assertThat(AuthTime.fromDb(stored)).isEqualTo(Instant.parse("2026-12-15T10:30:00.123456Z"));
	}
}
