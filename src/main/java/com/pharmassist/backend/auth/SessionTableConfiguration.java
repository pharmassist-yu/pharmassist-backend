package com.pharmassist.backend.auth;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.config.SessionRepositoryCustomizer;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;

/**
 * Makes Spring Session JDBC use the lowercase {@code spring_session_attributes} table created by V5.
 *
 * <p>Spring Session 4.2.0 builds the attributes table name as {@code %TABLE_NAME%_ATTRIBUTES}. With
 * {@code lower_case_table_names=0} (the Linux MySQL default) table names are case-sensitive, so
 * {@code spring_session_ATTRIBUTES} would not resolve. The five queries that use that table are
 * the 4.2.0 queries with only the suffix lowercased.
 *
 * <p>This customizer has the default (lowest) precedence, so it runs after Spring Boot's
 * {@code HIGHEST_PRECEDENCE} customizer, whose {@code setTableName} call resets every query.
 */
@Configuration(proxyBeanMethods = false)
class SessionTableConfiguration {

	static final String CREATE_SESSION_ATTRIBUTE_QUERY = """
			INSERT INTO %TABLE_NAME%_attributes (SESSION_PRIMARY_ID, ATTRIBUTE_NAME, ATTRIBUTE_BYTES)
			VALUES (?, ?, ?)
			""";

	static final String GET_SESSION_QUERY = """
			SELECT S.PRIMARY_ID, S.SESSION_ID, S.CREATION_TIME, S.LAST_ACCESS_TIME, S.MAX_INACTIVE_INTERVAL, SA.ATTRIBUTE_NAME, SA.ATTRIBUTE_BYTES
			FROM %TABLE_NAME% S
			LEFT JOIN %TABLE_NAME%_attributes SA ON S.PRIMARY_ID = SA.SESSION_PRIMARY_ID
			WHERE S.SESSION_ID = ?
			""";

	static final String UPDATE_SESSION_ATTRIBUTE_QUERY = """
			UPDATE %TABLE_NAME%_attributes
			SET ATTRIBUTE_BYTES = ?
			WHERE SESSION_PRIMARY_ID = ?
			AND ATTRIBUTE_NAME = ?
			""";

	static final String DELETE_SESSION_ATTRIBUTE_QUERY = """
			DELETE FROM %TABLE_NAME%_attributes
			WHERE SESSION_PRIMARY_ID = ?
			AND ATTRIBUTE_NAME = ?
			""";

	static final String LIST_SESSIONS_BY_PRINCIPAL_NAME_QUERY = """
			SELECT S.PRIMARY_ID, S.SESSION_ID, S.CREATION_TIME, S.LAST_ACCESS_TIME, S.MAX_INACTIVE_INTERVAL, SA.ATTRIBUTE_NAME, SA.ATTRIBUTE_BYTES
			FROM %TABLE_NAME% S
			LEFT JOIN %TABLE_NAME%_attributes SA ON S.PRIMARY_ID = SA.SESSION_PRIMARY_ID
			WHERE S.PRINCIPAL_NAME = ?
			""";

	@Bean
	SessionRepositoryCustomizer<JdbcIndexedSessionRepository> lowercaseSessionAttributesTable() {
		return SessionTableConfiguration::useLowercaseAttributesTable;
	}

	static void useLowercaseAttributesTable(JdbcIndexedSessionRepository repository) {
		repository.setCreateSessionAttributeQuery(CREATE_SESSION_ATTRIBUTE_QUERY);
		repository.setGetSessionQuery(GET_SESSION_QUERY);
		repository.setUpdateSessionAttributeQuery(UPDATE_SESSION_ATTRIBUTE_QUERY);
		repository.setDeleteSessionAttributeQuery(DELETE_SESSION_ATTRIBUTE_QUERY);
		repository.setListSessionsByPrincipalNameQuery(LIST_SESSIONS_BY_PRINCIPAL_NAME_QUERY);
	}
}
