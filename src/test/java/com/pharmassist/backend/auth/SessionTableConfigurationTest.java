package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.invocation.Invocation;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.session.FlushMode;
import org.springframework.session.Session;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.transaction.support.TransactionOperations;

/** SCRUM-132: Spring Session 4.2.0 queries must address the lowercase V5 tables. No database. */
class SessionTableConfigurationTest {

	private JdbcOperations jdbc;
	private JdbcIndexedSessionRepository repository;

	@BeforeEach
	@SuppressWarnings("unchecked")
	void configureLikeSpringBoot() {
		jdbc = mock(JdbcOperations.class);
		doReturn(List.of()).when(jdbc).query(anyString(), any(PreparedStatementSetter.class), any(ResultSetExtractor.class));
		repository = new JdbcIndexedSessionRepository(jdbc, TransactionOperations.withoutTransaction());
		// Boot's HIGHEST_PRECEDENCE customizer applies table-name and flush-mode first, then ours.
		repository.setTableName("spring_session");
		repository.setFlushMode(FlushMode.IMMEDIATE);
		new SessionTableConfiguration().lowercaseSessionAttributesTable().customize(repository);
	}

	@Test
	void everySessionQueryUsesOnlyTheLowercaseV5TableNames() {
		Session session = repository.createSession();
		session.setAttribute("synthetic", "first");
		session.setAttribute("synthetic", "second");
		session.removeAttribute("synthetic");
		repository.findById(session.getId());
		repository.findByIndexNameAndIndexValue(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, "1");
		repository.deleteById(session.getId());
		repository.cleanUpExpiredSessions();

		List<String> sql = executedSql();
		assertThat(sql).hasSizeGreaterThanOrEqualTo(8)
				.noneMatch(query -> query.contains("_ATTRIBUTES") || query.contains("SPRING_SESSION")
						|| query.contains("%TABLE_NAME%"));
		assertThat(sql).anyMatch(query -> query.startsWith("INSERT INTO spring_session_attributes"))
				.anyMatch(query -> query.startsWith("UPDATE spring_session_attributes"))
				.anyMatch(query -> query.startsWith("DELETE FROM spring_session_attributes"))
				.anyMatch(query -> query.contains("LEFT JOIN spring_session_attributes SA")
						&& query.contains("WHERE S.SESSION_ID = ?"))
				.anyMatch(query -> query.contains("LEFT JOIN spring_session_attributes SA")
						&& query.contains("WHERE S.PRINCIPAL_NAME = ?"))
				.anyMatch(query -> query.startsWith("INSERT INTO spring_session "));
	}

	@Test
	void immediateFlushPersistsTheSessionAndRotationKeepsItsPrimaryId() throws Exception {
		Session session = repository.createSession();
		ArgumentCaptor<PreparedStatementSetter> insert = ArgumentCaptor.forClass(PreparedStatementSetter.class);
		// The row exists as soon as the session is created, before the request completes.
		verify(jdbc).update(startsWith("INSERT INTO spring_session "), insert.capture());
		PreparedStatement inserted = mock(PreparedStatement.class);
		insert.getValue().setValues(inserted);
		ArgumentCaptor<String> primaryId = ArgumentCaptor.forClass(String.class);
		verify(inserted).setString(eq(1), primaryId.capture());

		String oldId = session.getId();
		String newId = session.changeSessionId();
		session.setAttribute("synthetic", "after-rotation");

		ArgumentCaptor<PreparedStatementSetter> update = ArgumentCaptor.forClass(PreparedStatementSetter.class);
		verify(jdbc).update(startsWith("UPDATE spring_session\n"), update.capture());
		PreparedStatement updated = mock(PreparedStatement.class);
		update.getValue().setValues(updated);
		assertThat(newId).isNotEqualTo(oldId);
		verify(updated).setString(1, newId);
		verify(updated).setString(6, primaryId.getValue());
	}

	@Test
	void customizerRunsAfterSpringBootsTableNameCustomizer() throws Exception {
		// Boot registers its customizer with HIGHEST_PRECEDENCE and setTableName resets all queries,
		// so ours must keep the default (lowest) precedence.
		assertThat(SessionTableConfiguration.class.getDeclaredMethod("lowercaseSessionAttributesTable")
				.getAnnotation(Order.class)).isNull();
		assertThat(SessionTableConfiguration.class.getAnnotation(Order.class)).isNull();
	}

	@Test
	void overriddenQueriesDifferFromSpringSession420OnlyInTheAttributesTableCase() throws Exception {
		// Guards the copied text: upper-casing the suffix must give back Spring's 4.2.0 query shape.
		for (String query : List.of(SessionTableConfiguration.CREATE_SESSION_ATTRIBUTE_QUERY,
				SessionTableConfiguration.GET_SESSION_QUERY, SessionTableConfiguration.UPDATE_SESSION_ATTRIBUTE_QUERY,
				SessionTableConfiguration.DELETE_SESSION_ATTRIBUTE_QUERY,
				SessionTableConfiguration.LIST_SESSIONS_BY_PRINCIPAL_NAME_QUERY)) {
			assertThat(query).contains("%TABLE_NAME%_attributes").doesNotContain("_ATTRIBUTES");
		}
		Path migration = Path.of("src/main/resources/db/migration/V5__create_patient_authentication_schema.sql");
		String v5 = Files.readString(migration, StandardCharsets.UTF_8);
		assertThat(v5).contains("CREATE TABLE spring_session (", "CREATE TABLE spring_session_attributes (");
	}

	private List<String> executedSql() {
		return mockingDetails(jdbc).getInvocations().stream()
				.map(Invocation::getArguments)
				.filter(arguments -> arguments.length > 0 && arguments[0] instanceof String)
				.map(arguments -> (String) arguments[0])
				.filter(Objects::nonNull)
				.toList();
	}

	private static String startsWith(String prefix) {
		return org.mockito.ArgumentMatchers.startsWith(prefix);
	}
}
