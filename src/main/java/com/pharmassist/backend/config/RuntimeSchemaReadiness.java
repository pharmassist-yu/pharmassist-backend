package com.pharmassist.backend.config;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.StringJoiner;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationState;
import org.springframework.beans.factory.InitializingBean;

/** Read-only deployment gate for runtimes whose database user cannot run migrations. */
public final class RuntimeSchemaReadiness implements InitializingBean {

	private final DataSource dataSource;

	RuntimeSchemaReadiness(DataSource dataSource) {
		this.dataSource = dataSource;
	}

	@Override
	public void afterPropertiesSet() {
		requireCurrentSchema(dataSource);
	}

	public static void requireCurrentSchema(DataSource dataSource) {
		// Distinguish an unreachable/untrusted database from an unmigrated schema. Only exception
		// type names are reported: JDBC messages may contain host or account details.
		try (Connection connection = dataSource.getConnection()) {
			if (!connection.isValid(5)) {
				throw new SQLException();
			}
		}
		catch (Exception exception) {
			throw unavailable(exception);
		}
		try {
			// Do not take connection settings from spring.flyway.*. Runtime and migration
			// inspection must use the same already-secured application DataSource.
			verifyHistory(Flyway.configure(RuntimeSchemaReadiness.class.getClassLoader())
					.dataSource(dataSource)
					.locations("classpath:db/migration")
					.table("flyway_schema_history")
					.cleanDisabled(true)
					.ignoreMigrationPatterns(new String[0])
					.load());
		}
		catch (Exception exception) {
			// JDBC/Flyway errors may contain connection details. Expose no cause or value.
			throw notReady();
		}
	}

	static void verifyHistory(Flyway inspector) {
		try {
			// validate/info only: never migrate, repair, baseline, clean or create history.
			// Clearing ignoreMigrationPatterns also rejects future/missing migrations.
			inspector.validate();
			var migrations = inspector.info().all();
			if (migrations.length == 0 || Arrays.stream(migrations).anyMatch(migration ->
					migration.getState() != MigrationState.SUCCESS || migration.getChecksum() == null)) {
				throw notReady();
			}
		}
		catch (Exception exception) {
			throw notReady();
		}
	}

	private static IllegalStateException unavailable(Throwable failure) {
		StringJoiner types = new StringJoiner(" <- ");
		for (Throwable cause = failure; cause != null && types.length() < 400; cause = cause.getCause()) {
			types.add(cause.getClass().getSimpleName());
		}
		return new IllegalStateException("Invalid deployment configuration [DATABASE_UNAVAILABLE]: "
				+ "runtime cannot open a verified database connection (" + types + ")");
	}

	private static IllegalStateException notReady() {
		return new IllegalStateException("Invalid deployment configuration [SCHEMA_NOT_READY]: "
				+ "Apply all reviewed application migrations with the one-shot migrator before starting runtime; "
				+ "schema history must be complete, successful and match the packaged checksums");
	}
}
