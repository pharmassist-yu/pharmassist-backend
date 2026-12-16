package com.pharmassist.backend;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.List;
import javax.sql.DataSource;
import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Integration test against the real MySQL database configured via DB_URL / DB_USERNAME / DB_PASSWORD.
 */
@IsolatedDatabaseTest
class DatabaseMigrationTest {

	@Autowired
	private DataSource dataSource;

	@Autowired
	private Flyway flyway;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Test
	void connectsToMySql8() throws Exception {
		try (Connection connection = dataSource.getConnection()) {
			DatabaseMetaData metaData = connection.getMetaData();
			assertThat(metaData.getDatabaseProductName()).isEqualTo("MySQL");
			assertThat(metaData.getDatabaseMajorVersion()).isEqualTo(8);
		}
	}

	@Test
	void initialMigrationIsApplied() {
		assertMigrationSucceeded("1");
	}

	@Test
	void coreMedicationSchemaMigrationIsApplied() {
		assertMigrationSucceeded("2");

		List<String> tables = jdbcTemplate.queryForList("""
				SELECT table_name FROM information_schema.tables
				WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE'
				""", String.class);
		assertThat(tables).contains(
				"pharmaceutical_form", "route_of_administration", "unit", "active_ingredient",
				"dataset_version", "source_document", "medication_product", "medication_source",
				"medication_route", "medication_active_ingredient");
	}

	@Test
	void sampleImportTrackingMigrationIsApplied() {
		assertMigrationSucceeded("2.1");

		Integer tables = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'sample_medication_import'",
				Integer.class);
		assertThat(tables).isEqualTo(1);
	}

	@Test
	void traceabilityMigrationsAreApplied() {
		assertMigrationSucceeded("3");
		assertMigrationSucceeded("4");

		Integer versionKeys = jdbcTemplate.queryForObject("""
				SELECT COUNT(*) FROM information_schema.referential_constraints
				WHERE constraint_schema = DATABASE()
				  AND constraint_name = 'fk_validation_record_product_version'
				""", Integer.class);
		assertThat(versionKeys).isEqualTo(1);
	}

	@Test
	void patientAuthenticationMigrationIsApplied() {
		assertMigrationSucceeded("5");

		List<String> tables = jdbcTemplate.queryForList("""
				SELECT table_name FROM information_schema.tables
				WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE'
				""", String.class);
		assertThat(tables).contains("user_account", "spring_session", "spring_session_attributes",
				"auth_session_activity", "auth_rate_limit");
	}

	@Test
        void patientTcknMigrationIsApplied() {
                assertMigrationSucceeded("6");

                List<String> tables = jdbcTemplate.queryForList("""
                                SELECT table_name
                                FROM information_schema.tables
                                WHERE table_schema = DATABASE()
                                  AND table_type = 'BASE TABLE'
                                """, String.class);

                assertThat(tables).contains(
                                "patient_tckn", "tckn_rate_limit");
        }

        private void assertMigrationSucceeded(String version) {
		assertThat(flyway.info().applied()).anySatisfy((MigrationInfo migration) -> {
			assertThat(migration.getVersion()).isNotNull();
			assertThat(migration.getVersion().getVersion()).isEqualTo(version);
			assertThat(migration.getState()).isEqualTo(MigrationState.SUCCESS);
		});
	}

	@Test
	void connectionCheckTableExists() {
		Integer tables = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'connection_check'",
				Integer.class);
		assertThat(tables).isEqualTo(1);
	}

	@Test
	@Transactional
	void connectionCheckTableAcceptsWrites() {
		jdbcTemplate.update("INSERT INTO connection_check (note) VALUES (?)", "integration-test");
		String note = jdbcTemplate.queryForObject(
				"SELECT note FROM connection_check WHERE note = 'integration-test'", String.class);
		assertThat(note).isEqualTo("integration-test");
		// @Transactional rolls the insert back after the test.
	}
}
