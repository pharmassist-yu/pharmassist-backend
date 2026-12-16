package com.pharmassist.backend.auth;

import java.time.Instant;
import java.time.LocalDateTime;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Persistent TCKN registration limits keyed by internal account ID.
 * No TCKN, email address or raw IP address is stored here.
 */
@Repository
class TcknRateLimitRepository {

    record State(
            Instant windowStartedAt,
            int attempts,
            Instant blockedUntil) {
    }

    private final JdbcTemplate jdbc;

    TcknRateLimitRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    State lock(long accountId, Instant now) {
        jdbc.update("""
                INSERT INTO tckn_rate_limit (
                    account_id,
                    window_started_at,
                    attempt_count
                ) VALUES (?, ?, 0)
                ON DUPLICATE KEY UPDATE account_id = account_id
                """,
                accountId,
                AuthTime.toDb(now));

        return jdbc.queryForObject("""
                SELECT window_started_at,
                       attempt_count,
                       blocked_until
                FROM tckn_rate_limit
                WHERE account_id = ?
                FOR UPDATE
                """,
                (row, index) -> new State(
                        AuthTime.fromDb(row.getObject(
                                "window_started_at",
                                LocalDateTime.class)),
                        row.getInt("attempt_count"),
                        nullableInstant(row.getObject(
                                "blocked_until",
                                LocalDateTime.class))),
                accountId);
    }

    void save(long accountId, State state) {
        jdbc.update("""
                UPDATE tckn_rate_limit
                SET window_started_at = ?,
                    attempt_count = ?,
                    blocked_until = ?
                WHERE account_id = ?
                """,
                AuthTime.toDb(state.windowStartedAt()),
                state.attempts(),
                state.blockedUntil() == null
                        ? null
                        : AuthTime.toDb(state.blockedUntil()),
                accountId);
    }

    static final String DELETE_EXPIRED = """
            DELETE /*+ INDEX(tckn_rate_limit
                    ix_tckn_rate_limit_window_started_at) */
            FROM tckn_rate_limit
            WHERE window_started_at <= ?
              AND (blocked_until IS NULL OR blocked_until <= ?)
            """;

    int deleteExpired(Instant windowCutoff, Instant now) {
        return jdbc.update(
                DELETE_EXPIRED,
                AuthTime.toDb(windowCutoff),
                AuthTime.toDb(now));
    }

    private static Instant nullableInstant(LocalDateTime value) {
        return value == null ? null : AuthTime.fromDb(value);
    }
}
