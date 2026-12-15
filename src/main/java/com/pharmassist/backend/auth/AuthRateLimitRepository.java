package com.pharmassist.backend.auth;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Parameterized access to {@code auth_rate_limit}. Subjects are HMAC values only; no email or IP is stored. */
@Repository
class AuthRateLimitRepository {

	/** One counted window per scope and subject; {@code blockedUntil} is null unless blocked. */
	record State(Instant windowStartedAt, int attempts, Instant blockedUntil) {
	}

	private final JdbcTemplate jdbc;

	AuthRateLimitRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Creates the row if needed, then locks it for the rest of the caller's transaction. Concurrent attempts
	 * for one subject are therefore counted one after another.
	 */
	State lock(RateLimitScope scope, byte[] subject, Instant now) {
		jdbc.update("""
				INSERT INTO auth_rate_limit (limit_scope, subject_hash, window_started_at, attempt_count)
				VALUES (?, ?, ?, 0)
				ON DUPLICATE KEY UPDATE limit_scope = limit_scope
				""", scope.name(), subject, AuthTime.toDb(now));
		return jdbc.queryForObject("""
				SELECT window_started_at, attempt_count, blocked_until
				FROM auth_rate_limit
				WHERE limit_scope = ? AND subject_hash = ?
				FOR UPDATE
				""", (row, index) -> new State(instant(row.getObject("window_started_at", LocalDateTime.class)),
				row.getInt("attempt_count"), instant(row.getObject("blocked_until", LocalDateTime.class))),
				scope.name(), subject);
	}

	void save(RateLimitScope scope, byte[] subject, State state) {
		jdbc.update("""
				UPDATE auth_rate_limit
				SET window_started_at = ?, attempt_count = ?, blocked_until = ?
				WHERE limit_scope = ? AND subject_hash = ?
				""", AuthTime.toDb(state.windowStartedAt()), state.attempts(), db(state.blockedUntil()), scope.name(),
				subject);
	}

	/** Starts the block once the window's attempts are used up; an existing block is never extended. */
	void blockIfExhausted(RateLimitScope scope, byte[] subject, Instant blockedUntil) {
		jdbc.update("""
				UPDATE auth_rate_limit
				SET blocked_until = ?
				WHERE limit_scope = ? AND subject_hash = ? AND attempt_count >= ? AND blocked_until IS NULL
				""", AuthTime.toDb(blockedUntil), scope.name(), subject, scope.maxAttempts);
	}

	void delete(RateLimitScope scope, byte[] subject) {
		jdbc.update("DELETE FROM auth_rate_limit WHERE limit_scope = ? AND subject_hash = ?", scope.name(), subject);
	}

	/** Gives back one counted attempt; a running block is kept. */
	void release(RateLimitScope scope, byte[] subject) {
		jdbc.update("""
				UPDATE auth_rate_limit
				SET attempt_count = GREATEST(attempt_count - 1, 0)
				WHERE limit_scope = ? AND subject_hash = ? AND blocked_until IS NULL
				""", scope.name(), subject);
	}

	/**
	 * Hourly cleanup. The index hint keeps it a range scan over expired windows: MySQL otherwise chooses a full
	 * scan, which under REPEATABLE READ locks every row, so admissions for live windows would wait for it.
	 */
	static final String DELETE_EXPIRED = """
			DELETE /*+ INDEX(auth_rate_limit ix_auth_rate_limit_window_started_at) */ FROM auth_rate_limit
			WHERE window_started_at <= ? AND (blocked_until IS NULL OR blocked_until <= ?)
			""";

	/** Rows whose window has ended and that are not blocked behave exactly like absent rows. */
	int deleteExpired(Instant windowCutoff, Instant now) {
		return jdbc.update(DELETE_EXPIRED, AuthTime.toDb(windowCutoff), AuthTime.toDb(now));
	}

	Optional<State> find(RateLimitScope scope, byte[] subject) {
		return jdbc.query("""
				SELECT window_started_at, attempt_count, blocked_until
				FROM auth_rate_limit
				WHERE limit_scope = ? AND subject_hash = ?
				""", (row, index) -> new State(instant(row.getObject("window_started_at", LocalDateTime.class)),
				row.getInt("attempt_count"), instant(row.getObject("blocked_until", LocalDateTime.class))),
				scope.name(), subject).stream().findFirst();
	}

	private static Instant instant(LocalDateTime value) {
		return value == null ? null : AuthTime.fromDb(value);
	}

	private static LocalDateTime db(Instant value) {
		return value == null ? null : AuthTime.toDb(value);
	}
}
