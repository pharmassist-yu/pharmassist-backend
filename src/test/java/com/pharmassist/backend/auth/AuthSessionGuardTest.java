package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import com.pharmassist.backend.auth.AuthSessionRepository.SessionAccount;

/** Per-request checks: revoked session, inactive account, changed role and the idle deadline. */
class AuthSessionGuardTest {

	private static final Instant NOW = Instant.parse("2026-12-15T12:00:00Z");
	private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
	private static final Authentication PATIENT_7 = UsernamePasswordAuthenticationToken.authenticated("7", null,
			List.of(new SimpleGrantedAuthority("ROLE_PATIENT")));

	@Test
	void aCurrentActiveSessionPasses() {
		assertThat(AuthSessionGuard.rejection(PATIENT_7, account(7, "PATIENT", true, Duration.ofMinutes(29)), CLOCK))
				.isNull();
	}

	@Test
	void idleDeadlineBoundary() {
		assertThat(AuthSessionGuard.rejection(PATIENT_7, account(7, "PATIENT", true, Duration.parse("PT29M59S")), CLOCK))
				.isNull();
		assertThat(AuthSessionGuard.rejection(PATIENT_7, account(7, "PATIENT", true, Duration.ofMinutes(30)), CLOCK))
				.isEqualTo(AuthError.SESSION_EXPIRED);
	}

	@Test
	void revokedInactiveOrChangedSessionsAreRejected() {
		assertThat(AuthSessionGuard.rejection(PATIENT_7, Optional.empty(), CLOCK)).isEqualTo(AuthError.UNAUTHENTICATED);
		assertThat(AuthSessionGuard.rejection(PATIENT_7, account(7, "PATIENT", false, Duration.ZERO), CLOCK))
				.isEqualTo(AuthError.UNAUTHENTICATED);
		assertThat(AuthSessionGuard.rejection(PATIENT_7, account(7, "ADMIN", true, Duration.ZERO), CLOCK))
				.isEqualTo(AuthError.UNAUTHENTICATED);
		assertThat(AuthSessionGuard.rejection(PATIENT_7, account(8, "PATIENT", true, Duration.ZERO), CLOCK))
				.isEqualTo(AuthError.UNAUTHENTICATED);
	}

	private static Optional<SessionAccount> account(long id, String role, boolean active, Duration idle) {
		return Optional.of(new SessionAccount(id, "patient@example.com", "Test User", role, active, NOW.minus(idle)));
	}
}
