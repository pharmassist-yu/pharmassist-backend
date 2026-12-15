package com.pharmassist.backend.auth;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The server-side idle deadline in {@code auth_session_activity}, joined to the current Spring Session row by
 * its (rotating) session ID and to the account. Rows are keyed by the stable {@code primary_id} and are deleted
 * with their session.
 */
@Repository
class AuthSessionRepository {

	/** The account behind an authenticated session, re-read from the database on every request. */
	record SessionAccount(long accountId, String email, String fullName, String role, boolean active,
			Instant lastActivityAt) {
		@Override
		public String toString() {
			return "SessionAccount[accountId=" + accountId + ", role=" + role + ", active=" + active + "]";
		}
	}

	private final JdbcTemplate jdbc;

	AuthSessionRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** Login: starts the idle deadline for a session row that has already been written. */
	int start(String sessionId, long accountId, Instant now) {
		return jdbc.update("""
				INSERT INTO auth_session_activity (session_primary_id, account_id, last_activity_at)
				SELECT primary_id, ?, ? FROM spring_session WHERE session_id = ?
				""", accountId, AuthTime.toDb(now), sessionId);
	}

	Optional<SessionAccount> find(String sessionId) {
		return jdbc.query("""
				SELECT a.account_id, a.last_activity_at, u.email, u.full_name, u.role, u.account_status
				FROM spring_session s
				JOIN auth_session_activity a ON a.session_primary_id = s.primary_id
				JOIN user_account u ON u.account_id = a.account_id
				WHERE s.session_id = ?
				""", (row, index) -> new SessionAccount(row.getLong("account_id"), row.getString("email"),
				row.getString("full_name"), row.getString("role"), "ACTIVE".equals(row.getString("account_status")),
				AuthTime.fromDb(row.getObject("last_activity_at", LocalDateTime.class))), sessionId)
				.stream().findFirst();
	}

	/**
	 * Qualifying activity, as one atomic statement: renews only a session that is still inside its deadline and
	 * whose account is active, and never moves the deadline backwards. Returns false for an expired, revoked or
	 * inactive session, which is then not renewed.
	 */
	boolean renew(String sessionId, long accountId, Instant now) {
		Instant cutoff = AuthTime.idleCutoff(now);
		int matched = jdbc.update("""
				UPDATE auth_session_activity a
				JOIN spring_session s ON s.primary_id = a.session_primary_id
				JOIN user_account u ON u.account_id = a.account_id
				SET a.last_activity_at = GREATEST(a.last_activity_at, ?)
				WHERE s.session_id = ? AND a.account_id = ? AND u.account_status = 'ACTIVE'
				  AND a.last_activity_at > ?
				""", AuthTime.toDb(now), sessionId, accountId, AuthTime.toDb(cutoff));
		if (matched > 0) {
			return true;
		}
		// With useAffectedRows=true an unchanged row reports 0; it is still valid only if inside the deadline.
		return find(sessionId).filter(account -> account.accountId() == accountId && account.active()
				&& account.lastActivityAt().isAfter(cutoff)).isPresent();
	}
}
