package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.session.Session;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * SCRUM-132: the Boot-configured Spring Session repository against the real V5 tables.
 * Not transactional: the repository commits in its own transactions, so rows are removed explicitly.
 */
@IsolatedDatabaseTest
class SessionPersistenceTest {

	@Autowired
	private JdbcIndexedSessionRepository repository;

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	void bootConfiguredRepositoryUsesTheLowercaseV5Tables() {
		for (String field : List.of("createSessionAttributeQuery", "getSessionQuery", "updateSessionAttributeQuery",
				"deleteSessionAttributeQuery", "listSessionsByPrincipalNameQuery")) {
			assertThat((String) ReflectionTestUtils.getField(repository, field)).as(field)
					.contains("spring_session_attributes").doesNotContain("_ATTRIBUTES");
		}
		assertThat((String) ReflectionTestUtils.getField(repository, "createSessionQuery"))
				.startsWith("INSERT INTO spring_session ");
	}

	@Test
	void rotationKeepsPrimaryIdAndSessionDeletionCascadesToAttributesAndActivity() {
		long accountId = syntheticAccount();
		Session session = repository.createSession();
		String newId = null;
		try {
			// Immediate flush: the row exists before any request would complete.
			String primaryId = primaryIdOf(session.getId());
			assertThat(primaryId).isNotNull();

			String oldId = session.getId();
			newId = session.changeSessionId();
			session.setAttribute("synthetic", "after-rotation");
			assertThat(primaryIdOf(newId)).isEqualTo(primaryId);
			assertThat(count("SELECT COUNT(*) FROM spring_session WHERE session_id = ?", oldId)).isZero();
			assertThat(count("SELECT COUNT(*) FROM spring_session_attributes WHERE session_primary_id = ?", primaryId))
					.isEqualTo(1);
			Session reloaded = repository.findById(newId);
			assertThat(reloaded).isNotNull();
			assertThat((String) reloaded.getAttribute("synthetic")).isEqualTo("after-rotation");

			// The planned login step: reference the stable primary_id through the current session ID.
			jdbc.update("""
					INSERT INTO auth_session_activity (session_primary_id, account_id, last_activity_at)
					SELECT primary_id, ?, UTC_TIMESTAMP(6) FROM spring_session WHERE session_id = ?
					""", accountId, newId);
			assertThat(count("SELECT COUNT(*) FROM auth_session_activity WHERE session_primary_id = ?", primaryId))
					.isEqualTo(1);

			repository.deleteById(newId);
			assertThat(count("SELECT COUNT(*) FROM spring_session_attributes WHERE session_primary_id = ?", primaryId))
					.isZero();
			assertThat(count("SELECT COUNT(*) FROM auth_session_activity WHERE session_primary_id = ?", primaryId))
					.isZero();
		}
		finally {
			repository.deleteById(newId != null ? newId : session.getId());
			jdbc.update("DELETE FROM user_account WHERE account_id = ?", accountId);
		}
	}

	private long syntheticAccount() {
		GeneratedKeyHolder key = new GeneratedKeyHolder();
		jdbc.update(connection -> {
			var statement = connection.prepareStatement("""
					INSERT INTO user_account (email, full_name, password_hash, role)
					VALUES (CONCAT('session-', UUID(), '@example.invalid'), 'Synthetic Session User',
					        '$argon2id$v=19$m=19456,t=2,p=1$c3ludGhldGlj$c3ludGhldGlj', 'PATIENT')
					""", new String[] { "account_id" });
			return statement;
		}, key);
		return key.getKey().longValue();
	}

	private String primaryIdOf(String sessionId) {
		return jdbc.query("SELECT primary_id FROM spring_session WHERE session_id = ?",
				(row, index) -> row.getString(1), sessionId).stream().findFirst().orElse(null);
	}

	private int count(String sql, String argument) {
		return jdbc.queryForObject(sql, Integer.class, argument);
	}
}
