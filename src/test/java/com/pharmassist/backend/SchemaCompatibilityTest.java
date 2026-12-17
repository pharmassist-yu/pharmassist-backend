package com.pharmassist.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import javax.sql.DataSource;
import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;

/** Real MySQL schema/data checks. All synthetic rows are rolled back after each test. */
@IsolatedDatabaseTest
@Transactional
class SchemaCompatibilityTest {

	private static final List<String> APPLICATION_TABLES = List.of("connection_check", "pharmaceutical_form",
			"route_of_administration", "unit", "active_ingredient", "dataset_version", "source_document",
			"medication_product", "medication_source", "medication_route", "medication_active_ingredient",
			"sample_medication_import", "medication_section_coverage", "validation_record",
			"user_account", "spring_session", "spring_session_attributes", "auth_session_activity", "auth_rate_limit",
			"patient_tckn", "tckn_rate_limit", "patient_health_profile", "patient_profile_list_state", "patient_profile_entry",
			"excipient", "excipient_source", "active_ingredient_retirement");

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private Flyway flyway;

	@Autowired
	private Environment environment;

	@Test
	void actualConnectedServerMatchesTheOptionalCompatibilityTarget() throws Exception {
		try (Connection connection = dataSource.getConnection()) {
			var metadata = connection.getMetaData();
			assertThat(metadata.getDatabaseProductName()).isEqualTo("MySQL");
			assertThat(metadata.getDatabaseMajorVersion()).isEqualTo(8);
			String expectedVersion = environment.getProperty("PHARMASSIST_TEST_MYSQL_VERSION");
			if (expectedVersion != null) {
				assertThat(metadata.getDatabaseMajorVersion() + "." + metadata.getDatabaseMinorVersion())
						.as("the real server's major/minor version").isEqualTo(expectedVersion);
			}
			try (Statement statement = connection.createStatement();
					var result = statement.executeQuery("SELECT @@server_uuid, DATABASE()")) {
				assertThat(result.next()).isTrue();
				assertThat(result.getString(2)).isNotBlank();
				String expectedUuid = environment.getProperty("PHARMASSIST_TEST_MYSQL_SERVER_UUID");
				if (expectedUuid != null) {
					assertThat(result.getString(1)).as("the actual connected server UUID")
							.isEqualToIgnoringCase(expectedUuid);
				}
			}
		}
	}

	@Test
	void flywayValidationPreservesAppliedHistoryAndChecksums() {
		String historyQuery = "SELECT installed_rank, version, description, type, script, checksum, success "
				+ "FROM flyway_schema_history ORDER BY installed_rank";
		List<Map<String, Object>> before = jdbc.queryForList(historyQuery);
		flyway.validate();
		flyway.validate();
		assertThat(flyway.info().pending()).isEmpty();
		assertThat(flyway.info().applied()).anySatisfy(migration -> {
			assertThat(migration.getVersion().getVersion()).isEqualTo("1");
			assertThat(migration.getChecksum()).isNotNull();
		});
		assertThat(flyway.info().applied()).anySatisfy(migration -> {
			assertThat(migration.getVersion().getVersion()).isEqualTo("2");
			assertThat(migration.getChecksum()).isNotNull();
		});
		for (String version : List.of("2.1", "3", "4", "5", "6", "7", "8", "9")) {
			assertThat(flyway.info().applied()).anySatisfy(migration -> {
				assertThat(migration.getVersion().getVersion()).isEqualTo(version);
				assertThat(migration.getChecksum()).isNotNull();
			});
		}
		assertThat(jdbc.queryForList(historyQuery)).isEqualTo(before);
	}

	@Test
	void encryptedProfileRetainsAccountOwnershipAndAppliedMigrationOrder() {
		var versions = jdbc.queryForList("""
				SELECT version FROM flyway_schema_history WHERE success=1 AND version IN ('1','2','2.1','3','4','5','6','7','8','9')
				ORDER BY installed_rank
				""", String.class);
		assertThat(versions).containsExactly("1", "2", "2.1", "3", "4", "5", "6", "7", "8", "9");
		assertThat(jdbc.queryForList("""
				SELECT CONCAT(table_name, '.', column_name, '->', referenced_table_name, '.', referenced_column_name)
				FROM information_schema.key_column_usage
				WHERE table_schema=DATABASE() AND referenced_table_schema=DATABASE()
				AND table_name IN ('patient_health_profile','patient_profile_list_state','patient_profile_entry')
				""", String.class)).containsExactlyInAnyOrder(
						"patient_health_profile.account_id->user_account.account_id",
						"patient_profile_list_state.account_id->user_account.account_id",
						"patient_profile_entry.account_id->patient_profile_list_state.account_id",
						"patient_profile_entry.list_kind->patient_profile_list_state.list_kind");
		assertThat(jdbc.queryForObject("""
				SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
				AND table_name IN ('patient_health_profile','patient_profile_list_state','patient_profile_entry')
				AND column_name='sealed_payload' AND data_type='mediumblob' AND is_nullable='NO'
				""", Integer.class)).isEqualTo(3);
	}

	@Test
	void applicationTablesRetainMigrationOwnedEngineCharsetAndCollations() {
		List<TableDefinition> tables = jdbc.query("""
				SELECT table_name, engine, table_collation FROM information_schema.tables
				WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE'
				""", (result, row) -> new TableDefinition(result.getString(1), result.getString(2), result.getString(3)));
		for (String table : APPLICATION_TABLES) {
			assertThat(tables).anySatisfy(row -> {
				assertThat(row.name()).isEqualTo(table);
				assertThat(row.engine()).isEqualTo("InnoDB");
				assertThat(row.collation()).isEqualTo("utf8mb4_unicode_ci");
			});
			assertThat(jdbc.queryForList("""
					SELECT character_set_name FROM information_schema.columns
					WHERE table_schema = DATABASE() AND table_name = ? AND character_set_name IS NOT NULL
					""", String.class, table)).as(table + " textual column charsets").allMatch("utf8mb4"::equals);
		}
		assertThat(jdbc.queryForObject("""
				SELECT collation_name FROM information_schema.columns
				WHERE table_schema = DATABASE() AND table_name = 'unit' AND column_name = 'code'
				""", String.class)).isEqualTo("utf8mb4_bin");
	}

	@Test
	void allSimpleAndCompositePrimaryKeysRetainTheirColumnOrder() {
		Map<String, List<String>> expected = Map.ofEntries(
				Map.entry("connection_check", List.of("id")),
				Map.entry("pharmaceutical_form", List.of("form_id")),
				Map.entry("route_of_administration", List.of("route_id")),
				Map.entry("unit", List.of("unit_id")),
				Map.entry("active_ingredient", List.of("ingredient_id")),
				Map.entry("dataset_version", List.of("dataset_version_id")),
				Map.entry("source_document", List.of("source_id")),
				Map.entry("medication_product", List.of("medication_id")),
				Map.entry("medication_source", List.of("medication_id", "source_id")),
				Map.entry("medication_route", List.of("medication_id", "route_id")),
				Map.entry("medication_active_ingredient", List.of("medication_id", "ingredient_id")),
				Map.entry("sample_medication_import", List.of("dataset_version_id", "sample_id")),
				Map.entry("medication_section_coverage", List.of("medication_id", "section")),
				Map.entry("validation_record", List.of("validation_id")),
				Map.entry("user_account", List.of("account_id")),
				Map.entry("spring_session", List.of("primary_id")),
				Map.entry("spring_session_attributes", List.of("session_primary_id", "attribute_name")),
				Map.entry("auth_session_activity", List.of("session_primary_id")),
				Map.entry("patient_health_profile", List.of("account_id")),
				Map.entry("patient_profile_list_state", List.of("account_id", "list_kind")),
				Map.entry("patient_profile_entry", List.of("account_id", "list_kind", "entry_id")),
				Map.entry("auth_rate_limit", List.of("limit_scope", "subject_hash")), Map.entry("patient_tckn", List.of("account_id")), Map.entry("tckn_rate_limit", List.of("account_id")),
				Map.entry("excipient", List.of("excipient_id")), Map.entry("excipient_source", List.of("excipient_id", "source_id", "source_text")));
		expected.forEach((table, columns) -> assertThat(jdbc.queryForList("""
				SELECT column_name FROM information_schema.key_column_usage
				WHERE constraint_schema = DATABASE() AND table_name = ? AND constraint_name = 'PRIMARY'
				ORDER BY ordinal_position
				""", String.class, table)).as(table + " primary key").containsExactlyElementsOf(columns));
	}

	@Test
	void allDeclaredForeignKeysArePresent() {
		assertThat(jdbc.queryForList("""
				SELECT constraint_name FROM information_schema.table_constraints
				WHERE constraint_schema = DATABASE() AND constraint_type = 'FOREIGN KEY'
				""", String.class)).contains(
				"fk_active_ingredient_moiety", "fk_source_document_superseded_by", "fk_medication_product_form",
				"fk_excipient_parent", "fk_excipient_dataset_version", "fk_excipient_source_excipient", "fk_excipient_source_document",
				"fk_medication_product_primary_source", "fk_medication_product_dataset_version",
				"fk_medication_source_product", "fk_medication_source_document", "fk_medication_route_route",
				"fk_medication_route_product_source", "fk_medication_ingredient_ingredient",
				"fk_medication_ingredient_strength_unit", "fk_medication_ingredient_per_unit",
				"fk_medication_ingredient_strength_basis", "fk_medication_ingredient_product_source",
				"fk_medication_ingredient_dataset_version", "fk_medication_section_coverage_product_source",
				"fk_validation_record_product_version", "fk_validation_record_dataset_version",
				"fk_spring_session_attributes_session", "fk_auth_session_activity_session",
				"fk_auth_session_activity_account", "fk_patient_tckn_account", "fk_tckn_rate_limit_account",
				"fk_health_profile_owner", "fk_profile_list_owner", "fk_profile_entry_list");
	}

	@ParameterizedTest
	@MethodSource("duplicateLookupValues")
	void uniqueLookupConstraintsRejectDuplicateValues(String lookup, String sql, String constraint) {
		Fixture fixture = fixture();
		long id = switch (lookup) {
			case "form" -> fixture.formId();
			case "route" -> fixture.routeId();
			case "unit" -> fixture.unitId();
			case "ingredient" -> fixture.firstIngredientId();
			case "dataset" -> fixture.datasetId();
			default -> throw new IllegalArgumentException("Unknown synthetic lookup");
		};
		assertSqlRejected(() -> jdbc.update(sql, id), 1062, constraint);
	}

	static Stream<Arguments> duplicateLookupValues() {
		return Stream.of(
				Arguments.of("form", "INSERT INTO pharmaceutical_form (code, name_tr) SELECT code, 'Synthetic duplicate' FROM pharmaceutical_form WHERE form_id = ?", "uq_pharmaceutical_form_code"),
				Arguments.of("route", "INSERT INTO route_of_administration (code, name_tr) SELECT code, 'Synthetic duplicate' FROM route_of_administration WHERE route_id = ?", "uq_administration_route_code"),
				Arguments.of("unit", "INSERT INTO unit (code, dimension, factor_to_base) SELECT code, 'MASS', 1 FROM unit WHERE unit_id = ?", "uq_unit_code"),
				Arguments.of("ingredient", "INSERT INTO active_ingredient (standard_name, name_tr) SELECT standard_name, 'Synthetic duplicate' FROM active_ingredient WHERE ingredient_id = ?", "uq_active_ingredient_standard_name"),
				Arguments.of("dataset", "INSERT INTO dataset_version (version_label) SELECT version_label FROM dataset_version WHERE dataset_version_id = ?", "uq_dataset_version_label"));
	}

	@Test
	void simpleAndCompositePrimaryKeysRejectDuplicateRows() {
		Fixture fixture = fixture();
		assertSqlRejected(() -> jdbc.update("INSERT INTO unit (unit_id, code, dimension, factor_to_base) VALUES (?, ?, 'MASS', 1)",
				fixture.unitId(), "new" + fixture.token()), 1062, "PRIMARY");
		assertSqlRejected(() -> jdbc.update("INSERT INTO medication_source (medication_id, source_id) VALUES (?, ?)",
				fixture.productId(), fixture.sourceId()), 1062, "PRIMARY");
		addIngredient(fixture, fixture.firstIngredientId(), fixture.sourceId());
		assertSqlRejected(() -> addIngredient(fixture, fixture.firstIngredientId(), fixture.sourceId()), 1062, "PRIMARY");
	}

	@Test
	void foreignKeysRejectOrphanReferencesAndReferencedParentDeletion() {
		Fixture fixture = fixture();
		assertSqlRejected(() -> jdbc.update("UPDATE medication_product SET form_id = ? WHERE medication_id = ?",
				Long.MAX_VALUE, fixture.productId()), 1452, "fk_medication_product_form");
		assertSqlRejected(() -> jdbc.update("INSERT INTO medication_source (medication_id, source_id) VALUES (?, ?)",
				fixture.productId(), Long.MAX_VALUE), 1452, "fk_medication_source_document");
		assertSqlRejected(() -> jdbc.update("DELETE FROM pharmaceutical_form WHERE form_id = ?",
				fixture.formId()), 1451, "fk_medication_product_form");
		assertSqlRejected(() -> jdbc.update("UPDATE active_ingredient SET moiety_ingredient_id = ? WHERE ingredient_id = ?",
				Long.MAX_VALUE, fixture.firstIngredientId()), 1452, "fk_active_ingredient_moiety");
		assertSqlRejected(() -> jdbc.update("UPDATE source_document SET superseded_by_source_id = ? WHERE source_id = ?",
				Long.MAX_VALUE, fixture.sourceId()), 1452, "fk_source_document_superseded_by");
	}

	@Test
	void routeAndIngredientSourcesMustBelongToTheirProduct() {
		Fixture fixture = fixture();
		assertSqlRejected(() -> jdbc.update("INSERT INTO medication_route (medication_id, route_id, source_id, source_section) VALUES (?, ?, ?, 'Synthetic section')",
				fixture.productId(), fixture.routeId(), fixture.otherSourceId()), 1452, "fk_medication_route_product_source");
		assertSqlRejected(() -> addIngredient(fixture, fixture.firstIngredientId(), fixture.otherSourceId()),
				1452, "fk_medication_ingredient_product_source");
	}

	@Test
	void eachDeclaredCheckConstraintRejectsInvalidData() {
		Fixture fixture = fixture();
		assertThat(jdbc.queryForList("""
				SELECT constraint_name FROM information_schema.table_constraints
				WHERE constraint_schema = DATABASE() AND constraint_type = 'CHECK'
				""", String.class)).contains("ck_unit_factor_positive", "ck_medication_product_combination",
				"ck_medication_product_verified_review", "ck_medication_ingredient_strength_positive",
				"ck_medication_ingredient_denominator", "ck_medication_section_coverage_source_section",
				"ck_validation_record_reviewer", "ck_validation_record_checked_fields",
				"ck_user_account_email", "ck_user_account_full_name", "ck_user_account_password_hash",
				"ck_user_account_deactivation", "ck_auth_rate_limit_attempt_count", "ck_patient_tckn_ciphertext_length",
				"ck_patient_tckn_key_version", "ck_tckn_rate_limit_attempt_count", "ck_health_profile_version",
				"ck_profile_list_version", "ck_profile_list_kind", "ck_profile_entry_version");
		assertSqlRejected(() -> jdbc.update("UPDATE unit SET factor_to_base = 0 WHERE unit_id = ?", fixture.unitId()),
				3819, "ck_unit_factor_positive");
		assertSqlRejected(() -> jdbc.update("UPDATE medication_product SET is_combination = 2 WHERE medication_id = ?", fixture.productId()),
				3819, "ck_medication_product_combination");
		assertSqlRejected(() -> jdbc.update("UPDATE medication_product SET validation_status = 'VERIFIED', last_review_date = NULL WHERE medication_id = ?", fixture.productId()),
				3819, "ck_medication_product_verified_review");
		addIngredient(fixture, fixture.firstIngredientId(), fixture.sourceId());
		assertSqlRejected(() -> jdbc.update("UPDATE medication_active_ingredient SET strength_value = 0 WHERE medication_id = ? AND ingredient_id = ?", fixture.productId(), fixture.firstIngredientId()),
				3819, "ck_medication_ingredient_strength_positive");
		assertSqlRejected(() -> jdbc.update("UPDATE medication_active_ingredient SET normalized_strength = -1 WHERE medication_id = ? AND ingredient_id = ?", fixture.productId(), fixture.firstIngredientId()),
				3819, "ck_medication_ingredient_strength_positive");
		assertSqlRejected(() -> jdbc.update("UPDATE medication_active_ingredient SET per_value = 1 WHERE medication_id = ? AND ingredient_id = ?", fixture.productId(), fixture.firstIngredientId()),
				3819, "ck_medication_ingredient_denominator");
	}

	@Test
	void profileChecksAndCompositeForeignKeyRejectInvalidRows() {
		long owner = insert("""
				INSERT INTO user_account(email,full_name,password_hash,role)
				VALUES (?, 'Synthetic User', '$argon2id$synthetic', 'PATIENT')
				""", UUID.randomUUID() + "@example.invalid");
		// Opaque bytes exercise SQL constraints only. No encryption claim is made by this test.
		assertSqlRejected(() -> jdbc.update("""
				INSERT INTO patient_health_profile(account_id,row_version,sealed_payload) VALUES (?,0,X'01')
				""", owner), 3819, "ck_health_profile_version");
		String list = "INSERT INTO patient_profile_list_state(account_id,list_kind,row_version,sealed_payload) VALUES (?,?,?,X'01')";
		assertSqlRejected(() -> jdbc.update(list, owner, "ACTIVE", 0), 3819, "ck_profile_list_version");
		assertSqlRejected(() -> jdbc.update(list, owner, "active", 1), 3819, "ck_profile_list_kind");
		jdbc.update(list, owner, "ACTIVE", 1);
		String entry = """
				INSERT INTO patient_profile_entry(account_id,list_kind,entry_id,row_version,sealed_payload)
				VALUES (?,?,?, ?,X'01')
				""";
		String id = UUID.randomUUID().toString();
		assertSqlRejected(() -> jdbc.update(entry, owner, "ACTIVE", id, 0), 3819, "ck_profile_entry_version");
		assertSqlRejected(() -> jdbc.update(entry, owner, "EXCIPIENT", id, 1), 1452, "fk_profile_entry_list");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM patient_profile_entry WHERE account_id=?", Integer.class, owner))
				.isZero();
	}

	@Test
	void authenticationTablesEnforceKeysChecksMatchingCollationsAndSessionCascade() {
		// MySQL requires identical charset/collation on string foreign-key columns.
		assertThat(jdbc.queryForList("""
				SELECT CONCAT(table_name, '.', column_name, '=', character_set_name, '/', collation_name)
				FROM information_schema.columns
				WHERE table_schema = DATABASE() AND (table_name, column_name) IN (('spring_session', 'primary_id'),
				      ('spring_session_attributes', 'session_primary_id'), ('auth_session_activity', 'session_primary_id'))
				ORDER BY table_name
				""", String.class)).containsExactly("auth_session_activity.session_primary_id=utf8mb4/utf8mb4_bin",
				"spring_session.primary_id=utf8mb4/utf8mb4_bin",
				"spring_session_attributes.session_primary_id=utf8mb4/utf8mb4_bin");

		String email = "synthetic-" + UUID.randomUUID() + "@example.invalid";
		String insertAccount = "INSERT INTO user_account (email, full_name, password_hash, role) VALUES (?, 'Synthetic User', ?, ?)";
		String hash = "$argon2id$v=19$m=19456,t=2,p=1$c3ludGhldGlj$c3ludGhldGlj";
		jdbc.update(insertAccount, email, hash, "PATIENT");
		long accountId = jdbc.queryForObject("SELECT account_id FROM user_account WHERE email = ?", Long.class, email);
		assertThat(jdbc.queryForObject("SELECT account_status FROM user_account WHERE account_id = ?", String.class, accountId))
				.isEqualTo("ACTIVE");
		assertSqlRejected(() -> jdbc.update(insertAccount, email.toUpperCase(java.util.Locale.ROOT), hash, "PATIENT"),
				1062, "uq_user_account_email");
		assertSqlRejected(() -> jdbc.update(insertAccount, "other-" + email, hash, "SUPERUSER"), 1265, "role");
		assertSqlRejected(() -> jdbc.update("UPDATE user_account SET password_hash = 'plaintext password' WHERE account_id = ?",
				accountId), 3819, "ck_user_account_password_hash");
		assertSqlRejected(() -> jdbc.update("UPDATE user_account SET account_status = 'INACTIVE' WHERE account_id = ?",
				accountId), 3819, "ck_user_account_deactivation");
		assertSqlRejected(() -> jdbc.update("UPDATE user_account SET deactivated_at = UTC_TIMESTAMP(6) WHERE account_id = ?",
				accountId), 3819, "ck_user_account_deactivation");
		assertSqlRejected(() -> jdbc.update("UPDATE user_account SET full_name = '  ' WHERE account_id = ?", accountId),
				3819, "ck_user_account_full_name");
		assertSqlRejected(() -> jdbc.update("UPDATE user_account SET email = ' ' WHERE account_id = ?", accountId),
				3819, "ck_user_account_email");
		assertSqlRejected(() -> jdbc.update("""
				INSERT INTO auth_rate_limit (limit_scope, subject_hash, window_started_at, attempt_count)
				VALUES ('LOGIN_IP', UNHEX(SHA2('synthetic', 256)), UTC_TIMESTAMP(6), -1)
				"""), 3819, "ck_auth_rate_limit_attempt_count");

		String primaryId = UUID.randomUUID().toString();
		jdbc.update("""
				INSERT INTO spring_session (primary_id, session_id, creation_time, last_access_time,
				    max_inactive_interval, expiry_time, principal_name) VALUES (?, ?, 0, 0, 1800, 1800000, ?)
				""", primaryId, UUID.randomUUID().toString(), Long.toString(accountId));
		jdbc.update("INSERT INTO spring_session_attributes (session_primary_id, attribute_name, attribute_bytes) VALUES (?, 'a', X'00')",
				primaryId);
		// Attribute names are case-sensitive Java map keys.
		jdbc.update("INSERT INTO spring_session_attributes (session_primary_id, attribute_name, attribute_bytes) VALUES (?, 'A', X'00')",
				primaryId);
		String insertActivity = "INSERT INTO auth_session_activity (session_primary_id, account_id, last_activity_at) VALUES (?, ?, UTC_TIMESTAMP(6))";
		assertSqlRejected(() -> jdbc.update(insertActivity, UUID.randomUUID().toString(), accountId),
				1452, "fk_auth_session_activity_session");
		assertSqlRejected(() -> jdbc.update(insertActivity, primaryId, Long.MAX_VALUE), 1452, "fk_auth_session_activity_account");
		jdbc.update(insertActivity, primaryId, accountId);
		assertSqlRejected(() -> jdbc.update("DELETE FROM user_account WHERE account_id = ?", accountId),
				1451, "fk_auth_session_activity_account");

		jdbc.update("DELETE FROM spring_session WHERE primary_id = ?", primaryId);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM spring_session_attributes WHERE session_primary_id = ?",
				Integer.class, primaryId)).isZero();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_session_activity WHERE session_primary_id = ?",
				Integer.class, primaryId)).isZero();
	}

	@ParameterizedTest
	@ValueSource(strings = { "per_value = NULL, per_unit_id = NULL", "per_value = 0, per_unit_id = strength_unit_id",
			"per_value = 1, per_unit_id = NULL" })
	void nonUnitDoseConcentrationsRequireAPositiveDenominatorAndItsUnit(String invalidDenominator) {
		Fixture fixture = fixture();
		addIngredient(fixture, fixture.firstIngredientId(), fixture.sourceId());
		// The SQL fragments are fixed test cases; no external input is interpolated.
		assertSqlRejected(() -> jdbc.update("UPDATE medication_active_ingredient SET concentration_basis = 'PER_VOLUME', "
				+ invalidDenominator + " WHERE medication_id = ? AND ingredient_id = ?",
				fixture.productId(), fixture.firstIngredientId()), 3819, "ck_medication_ingredient_denominator");
	}

	@Test
	void decimalColumnsPreserveTheirDeclaredPrecisionAndScale() {
		Fixture fixture = fixture();
		addIngredient(fixture, fixture.firstIngredientId(), fixture.sourceId());
		BigDecimal strength = new BigDecimal("99999999.123456");
		BigDecimal normalized = new BigDecimal("99999999999.123456789");
		BigDecimal factor = new BigDecimal("999999999999999.123456789012345");
		jdbc.update("UPDATE medication_active_ingredient SET strength_value = ?, normalized_strength = ?, concentration_basis = 'PER_VOLUME', per_value = 0.000001, per_unit_id = ? WHERE medication_id = ? AND ingredient_id = ?",
				strength, normalized, fixture.unitId(), fixture.productId(), fixture.firstIngredientId());
		jdbc.update("UPDATE unit SET factor_to_base = ? WHERE unit_id = ?", factor, fixture.unitId());
		assertThat(jdbc.queryForObject("SELECT strength_value FROM medication_active_ingredient WHERE medication_id = ? AND ingredient_id = ?", BigDecimal.class,
				fixture.productId(), fixture.firstIngredientId())).isEqualByComparingTo(strength).hasScaleOf(6);
		assertThat(jdbc.queryForObject("SELECT normalized_strength FROM medication_active_ingredient WHERE medication_id = ? AND ingredient_id = ?", BigDecimal.class,
				fixture.productId(), fixture.firstIngredientId())).isEqualByComparingTo(normalized).hasScaleOf(9);
		assertThat(jdbc.queryForObject("SELECT factor_to_base FROM unit WHERE unit_id = ?", BigDecimal.class,
				fixture.unitId())).isEqualByComparingTo(factor).hasScaleOf(15);
	}

	@ParameterizedTest
	@ValueSource(strings = { "strength_value", "normalized_strength", "factor_to_base" })
	void strictSqlModeRejectsDecimalOverflowInsteadOfSilentlyClipping(String column) {
		Fixture fixture = fixture();
		addIngredient(fixture, fixture.firstIngredientId(), fixture.sourceId());
		if (column.equals("factor_to_base")) {
			assertSqlRejected(() -> jdbc.update("UPDATE unit SET factor_to_base = ? WHERE unit_id = ?",
					new BigDecimal("1000000000000000.000000000000000"), fixture.unitId()), 1264, column);
		}
		else {
			BigDecimal overflow = new BigDecimal(column.equals("strength_value")
					? "100000000.000000" : "100000000000.000000000");
			assertSqlRejected(() -> jdbc.update("UPDATE medication_active_ingredient SET " + column
					+ " = ? WHERE medication_id = ? AND ingredient_id = ?", overflow,
					fixture.productId(), fixture.firstIngredientId()), 1264, column);
		}
	}

	@Test
	void turkishAndSupplementaryUnicodeCharactersRoundTripWithoutLoss() {
		Fixture fixture = fixture();
		String text = "Sentetik İlaç: çığ, şişe, öğün, Iıİi ve 🧪";
		jdbc.update("UPDATE medication_product SET product_name = ? WHERE medication_id = ?", text, fixture.productId());
		jdbc.update("UPDATE active_ingredient SET name_tr = ? WHERE ingredient_id = ?", text, fixture.firstIngredientId());
		jdbc.update("UPDATE source_document SET title = ? WHERE source_id = ?", text, fixture.sourceId());
		assertThat(jdbc.queryForObject("SELECT product_name FROM medication_product WHERE medication_id = ?", String.class,
				fixture.productId())).isEqualTo(text);
		assertThat(jdbc.queryForObject("SELECT name_tr FROM active_ingredient WHERE ingredient_id = ?", String.class,
				fixture.firstIngredientId())).isEqualTo(text);
		assertThat(jdbc.queryForObject("SELECT title FROM source_document WHERE source_id = ?", String.class,
				fixture.sourceId())).isEqualTo(text);
	}

	@Test
	void unitCodeBinaryCollationPreservesCaseSensitiveUniqueness() {
		String suffix = UUID.randomUUID().toString().substring(0, 12);
		String lower = "mg" + suffix;
		String upper = "MG" + suffix;
		insert("INSERT INTO unit (code, dimension, factor_to_base) VALUES (?, 'MASS', 1)", lower);
		insert("INSERT INTO unit (code, dimension, factor_to_base) VALUES (?, 'MASS', 1)", upper);
		assertThat(jdbc.queryForList("SELECT code FROM unit WHERE code IN (?, ?)", String.class, lower, upper))
				.containsExactlyInAnyOrder(lower, upper);
	}

	@Test
	void dateDatetimeMicrosecondsAndServerGeneratedTimestampsRetainTheirSemantics() {
		Fixture fixture = fixture();
		LocalDateTime precise = LocalDateTime.of(2020, 1, 2, 3, 4, 5, 123456000);
		jdbc.update("UPDATE dataset_version SET released_at = ? WHERE dataset_version_id = ?", precise, fixture.datasetId());
		jdbc.update("UPDATE medication_product SET created_at = ?, updated_at = ? WHERE medication_id = ?", precise, precise, fixture.productId());
		assertThat(jdbc.<LocalDateTime>queryForObject("SELECT released_at FROM dataset_version WHERE dataset_version_id = ?",
				(result, row) -> result.getObject(1, LocalDateTime.class), fixture.datasetId())).isEqualTo(precise);
		assertThat(jdbc.<LocalDateTime>queryForObject("SELECT created_at FROM medication_product WHERE medication_id = ?",
				(result, row) -> result.getObject(1, LocalDateTime.class), fixture.productId())).isEqualTo(precise);
		assertThat(jdbc.<LocalDate>queryForObject("SELECT document_version_date FROM source_document WHERE source_id = ?",
				(result, row) -> result.getObject(1, LocalDate.class), fixture.sourceId())).isEqualTo(LocalDate.of(2026, 1, 1));
		jdbc.update("UPDATE medication_product SET product_name = ? WHERE medication_id = ?", "Synthetic update " + fixture.token(), fixture.productId());
		assertThat(jdbc.<LocalDateTime>queryForObject("SELECT updated_at FROM medication_product WHERE medication_id = ?",
				(result, row) -> result.getObject(1, LocalDateTime.class), fixture.productId())).isAfter(precise);
		long checkId = insert("INSERT INTO connection_check (note) VALUES (?)", "Synthetic timestamp " + fixture.token());
		assertThat(jdbc.queryForObject("SELECT ABS(TIMESTAMPDIFF(SECOND, created_at, CURRENT_TIMESTAMP)) FROM connection_check WHERE id = ?",
				Long.class, checkId)).isBetween(0L, 60L);
	}

	@Test
	void aSyntheticCombinationProductKeepsDistinctIngredientsAndTheirLinkedSources() {
		Fixture fixture = fixture();
		jdbc.update("INSERT INTO medication_source (medication_id, source_id) VALUES (?, ?)", fixture.productId(), fixture.otherSourceId());
		addIngredient(fixture, fixture.firstIngredientId(), fixture.sourceId());
		addIngredient(fixture, fixture.secondIngredientId(), fixture.otherSourceId());
		jdbc.update("INSERT INTO medication_route (medication_id, route_id, source_id, source_section) VALUES (?, ?, ?, 'Synthetic route section')",
				fixture.productId(), fixture.routeId(), fixture.sourceId());
		assertThat(jdbc.queryForObject("SELECT is_combination FROM medication_product WHERE medication_id = ?", Boolean.class,
				fixture.productId())).isTrue();
		assertThat(jdbc.queryForList("""
				SELECT i.ingredient_id FROM medication_active_ingredient i
				JOIN medication_source s ON s.medication_id = i.medication_id AND s.source_id = i.source_id
				JOIN active_ingredient a ON a.ingredient_id = i.ingredient_id
				WHERE i.medication_id = ? AND i.dataset_version_id = ?
				""", Long.class, fixture.productId(), fixture.datasetId()))
				.containsExactlyInAnyOrder(fixture.firstIngredientId(), fixture.secondIngredientId());
		assertThat(jdbc.queryForList("SELECT source_id FROM medication_active_ingredient WHERE medication_id = ?", Long.class,
				fixture.productId())).containsExactlyInAnyOrder(fixture.sourceId(), fixture.otherSourceId());
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM medication_route WHERE medication_id = ? AND source_id = ?", Integer.class,
				fixture.productId(), fixture.sourceId())).isEqualTo(1);
	}

	@Test
	void profileUsesExistingDoseUnitsAndReviewedProductSnapshots() {
		var catalog = new com.pharmassist.backend.medication.ProfileMedicationCatalog(jdbc);
		var f = fixture();
		long timeUnit = insert("INSERT INTO unit (code, dimension, factor_to_base) VALUES (?, 'TIME', 1)", "t" + f.token());
		assertThat(catalog.unit(timeUnit)).isEmpty();
		assertThat(catalog.unit(f.unitId())).isPresent();
		assertThat(catalog.units()).extracting(com.pharmassist.backend.medication.ProfileMedicationCatalog.Unit::doseUnitId)
				.contains(f.unitId()).doesNotContain(timeUnit);
		assertThat(catalog.product(f.productId())).isEmpty();
		jdbc.update("UPDATE medication_product SET validation_status='VERIFIED', last_review_date='2026-01-03' WHERE medication_id=?",
				f.productId());
		assertThat(catalog.product(f.productId())).isEmpty();
		jdbc.update("""
				INSERT INTO validation_record (medication_id, reviewer, review_date, outcome, checked_fields, dataset_version_id)
				VALUES (?, 'Synthetic', '2026-01-03', 'APPROVED', JSON_ARRAY('record'), ?)
				""", f.productId(), f.datasetId());
		assertThat(catalog.product(f.productId()).orElseThrow().datasetVersionId()).isEqualTo(f.datasetId());
		jdbc.update("UPDATE medication_product SET validation_status='WITHDRAWN' WHERE medication_id=?", f.productId());
		assertThat(catalog.product(f.productId())).isEmpty();
	}

	private Fixture fixture() {
		String token = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		long form = insert("INSERT INTO pharmaceutical_form (code, name_tr) VALUES (?, 'Sentetik form')", "f" + token);
		long route = insert("INSERT INTO route_of_administration (code, name_tr) VALUES (?, 'Sentetik yol')", "r" + token);
		long unit = insert("INSERT INTO unit (code, dimension, factor_to_base) VALUES (?, 'MASS', 1)", "u" + token);
		long ingredientA = insert("INSERT INTO active_ingredient (standard_name, name_tr) VALUES (?, 'Sentetik bileşen A')", "Synthetic-A-" + token);
		long ingredientB = insert("INSERT INTO active_ingredient (standard_name, name_tr) VALUES (?, 'Sentetik bileşen B')", "Synthetic-B-" + token);
		long dataset = insert("INSERT INTO dataset_version (version_label) VALUES (?)", "it-" + token);
		long source = insertSource("A-" + token);
		long otherSource = insertSource("B-" + token);
		long product = insert("""
				INSERT INTO medication_product (product_name, form_id, is_combination, primary_source_id, dataset_version_id)
				VALUES (?, ?, 1, ?, ?)
				""", "Sentetik kombinasyon " + token, form, source, dataset);
		jdbc.update("INSERT INTO medication_source (medication_id, source_id) VALUES (?, ?)", product, source);
		return new Fixture(token, form, route, unit, ingredientA, ingredientB, dataset, source, otherSource, product);
	}

	private long insertSource(String suffix) {
		return insert("""
				INSERT INTO source_document (document_type, title, url, document_version_date, access_date, last_review_date, file_sha256)
				VALUES ('SMPC_KUB', ?, ?, '2026-01-01', '2026-01-02', '2026-01-03', ?)
				""", "Sentetik kaynak " + suffix, "https://example.invalid/synthetic/" + suffix, "0".repeat(64));
	}

	private void addIngredient(Fixture fixture, long ingredient, long source) {
		jdbc.update("""
				INSERT INTO medication_active_ingredient (medication_id, ingredient_id, strength_value, strength_unit_id,
				concentration_basis, strength_text_source, normalized_strength, source_id, source_section, dataset_version_id)
				VALUES (?, ?, 1.250000, ?, 'PER_UNIT_DOSE', 'Synthetic 1.25 units', 1.250000000, ?, 'Synthetic section', ?)
				""", fixture.productId(), ingredient, fixture.unitId(), source, fixture.datasetId());
	}

	private long insert(String sql, Object... arguments) {
		GeneratedKeyHolder keys = new GeneratedKeyHolder();
		jdbc.update(connection -> {
			PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
			for (int index = 0; index < arguments.length; index++) {
				statement.setObject(index + 1, arguments[index]);
			}
			return statement;
		}, keys);
		assertThat(keys.getKey()).isNotNull();
		return keys.getKey().longValue();
	}

	private void assertSqlRejected(Runnable operation, int errorCode, String constraintOrColumn) {
		assertThatThrownBy(operation::run).isInstanceOf(DataAccessException.class).satisfies(failure -> {
			assertThat(failure.getCause()).isInstanceOf(SQLException.class);
			SQLException databaseError = (SQLException) failure.getCause();
			assertThat(databaseError.getErrorCode()).isEqualTo(errorCode);
			assertThat(databaseError.getMessage()).contains(constraintOrColumn);
		});
	}

	private record Fixture(String token, long formId, long routeId, long unitId, long firstIngredientId,
			long secondIngredientId, long datasetId, long sourceId, long otherSourceId, long productId) {
	}

	private record TableDefinition(String name, String engine, String collation) {
	}
}
