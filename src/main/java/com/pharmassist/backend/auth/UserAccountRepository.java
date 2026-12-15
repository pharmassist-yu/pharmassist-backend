package com.pharmassist.backend.auth;

import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Parameterized access to {@code user_account}. */
@Repository
class UserAccountRepository {

	record Account(long id, String email, String fullName, String passwordHash, String role, boolean active) {
		@Override
		public String toString() {
			return "Account[id=" + id + ", role=" + role + ", active=" + active + "]";
		}
	}

	private final JdbcTemplate jdbc;

	UserAccountRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Public registration: the role is the literal {@code PATIENT} in the statement, never a parameter. The
	 * unique email key rejects duplicates, including inactive accounts, with {@code DuplicateKeyException}.
	 */
	void insertPatient(String email, String fullName, String passwordHash) {
		jdbc.update("""
				INSERT INTO user_account (email, full_name, password_hash, role, account_status)
				VALUES (?, ?, ?, 'PATIENT', 'ACTIVE')
				""", email, fullName, passwordHash);
	}

	Optional<Account> findByEmail(String email) {
		return jdbc.query("""
				SELECT account_id, email, full_name, password_hash, role, account_status
				FROM user_account
				WHERE email = ?
				""", (row, index) -> new Account(row.getLong("account_id"), row.getString("email"),
				row.getString("full_name"), row.getString("password_hash"), row.getString("role"),
				"ACTIVE".equals(row.getString("account_status"))), email).stream().findFirst();
	}
}
