package com.pharmassist.backend.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import com.pharmassist.migration.MigrationApplication;
import com.zaxxer.hikari.HikariConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/** Exercises the real ConfigData/initializer startup path without making database connections. */
class StagingConfigurationTest {

	private static final String VALID_URL = "jdbc:mysql://db.example.test:3306/pharmassist?sslMode=VERIFY_IDENTITY";
	private static final String TEST_PASSWORD = "synthetic-db-password-do-not-log";
	private static final String TRUSTSTORE_PASSWORD = "synthetic-truststore-password-do-not-log";
	private static final AtomicInteger BEANS_CREATED = new AtomicInteger();

	@TempDir
	Path temporaryDirectory;

	private Path truststore;

	private String rateLimitKey;
	private String tcknEncryptionKey;
	private String tcknLookupKey;

	private final List<String> rejectedValues = new ArrayList<>();


	@BeforeEach
	void createIsolatedTruststore() throws Exception {
		BEANS_CREATED.set(0);
		rateLimitKey = randomKey(32);
		tcknEncryptionKey = randomKey(32);
		tcknLookupKey = randomKey(32);
		truststore = temporaryDirectory.resolve("mysql-truststore.p12");
		KeyStore keyStore = KeyStore.getInstance("PKCS12");
		keyStore.load(null, TRUSTSTORE_PASSWORD.toCharArray());
		try (OutputStream output = Files.newOutputStream(truststore)) {
			keyStore.store(output, TRUSTSTORE_PASSWORD.toCharArray());
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "DB_URL", "DB_USERNAME", "DB_PASSWORD", "PHARMASSIST_CORS_ALLOWED_ORIGINS",
			"DB_TRUSTSTORE_URL", "DB_TRUSTSTORE_PASSWORD", "PHARMASSIST_RATE_LIMIT_HMAC_KEY",
			"PHARMASSIST_TCKN_ENCRYPTION_KEY", "PHARMASSIST_TCKN_LOOKUP_HMAC_KEY" })
	void missingRequiredVariableFailsBeforeAnyBeanIsCreated(String variable) {
		Map<String, Object> variables = stagingVariables();
		variables.remove(variable);
		assertRejected(variables, Map.of(), "REQUIRED_VARIABLE", variable);
	}

	@ParameterizedTest
	@MethodSource("requiredVariableBlanks")
	void emptyOrWhitespaceRequiredVariableFailsBeforeAnyBeanIsCreated(String variable, String blank) {
		Map<String, Object> variables = stagingVariables();
		variables.put(variable, blank);
		assertRejected(variables, Map.of(), "REQUIRED_VARIABLE", variable);
	}

	static Stream<Arguments> requiredVariableBlanks() {
		return Stream.of("DB_URL", "DB_USERNAME", "DB_PASSWORD", "PHARMASSIST_CORS_ALLOWED_ORIGINS",
				"DB_TRUSTSTORE_URL", "DB_TRUSTSTORE_PASSWORD", "PHARMASSIST_RATE_LIMIT_HMAC_KEY",
				"PHARMASSIST_TCKN_ENCRYPTION_KEY", "PHARMASSIST_TCKN_LOOKUP_HMAC_KEY")
				.flatMap(variable -> Stream.of("", "   ").map(blank -> Arguments.of(variable, blank)));
	}

	@ParameterizedTest
	@ValueSource(strings = { "DISABLED", "PREFERRED", "REQUIRED", "VERIFY_CA", "", "verify_identity" })
	void rejectsEveryModeExceptExplicitVerifyIdentity(String mode) {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_URL", "jdbc:mysql://db.example.test:3306/pharmassist?sslMode=" + mode);
		assertRejected(variables, Map.of(), mode.isEmpty() ? "DB_URL_PARAMETER" : "DB_URL_TLS", "DB_URL");
	}

	@ParameterizedTest
	@MethodSource("unsafeUrls")
	void rejectsUrlBypassesMalformedUrlsAndUrlSecrets(String url, String rule) {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_URL", url);
		assertRejected(variables, Map.of(), rule, "DB_URL");
	}

	static Stream<Arguments> unsafeUrls() {
		return Stream.of(
				Arguments.of("jdbc:mysql://db.example.test:3306/pharmassist", "DB_URL_TLS"),
				Arguments.of("jdbc:mysql://db.example.test:3306/pharmassist?useSSL=true&requireSSL=true", "DB_URL_PARAMETER"),
				Arguments.of(VALID_URL + "&sslMode=DISABLED", "DB_URL_PARAMETER"),
				Arguments.of("jdbc:mysql://db.example.test:3306/pharmassist?sslMode=DISABLED&sslMode=VERIFY_IDENTITY", "DB_URL_PARAMETER"),
				Arguments.of(VALID_URL + "&SSLMODE=DISABLED", "DB_URL_PARAMETER"),
				Arguments.of("jdbc:mysql://db.example.test:3306/pharmassist?%73slMode=VERIFY_IDENTITY", "DB_URL_FORMAT"),
				Arguments.of(VALID_URL + "&useConfigs=maxPerformance", "DB_URL_PARAMETER"),
				Arguments.of(VALID_URL + "&socketFactory=example.UnsafeFactory", "DB_URL_PARAMETER"),
				Arguments.of(VALID_URL + "&useSSL=false", "DB_URL_PARAMETER"),
				Arguments.of(VALID_URL + "&password=synthetic-url-secret", "DB_URL_PARAMETER"),
				Arguments.of("jdbc:mysql://synthetic-user:synthetic-url-secret@db.example.test:3306/pharmassist?sslMode=VERIFY_IDENTITY", "DB_URL_FORMAT"),
				Arguments.of("jdbc:mysql://db.example.test,other.example.test/pharmassist?sslMode=VERIFY_IDENTITY", "DB_URL_FORMAT"),
				Arguments.of("jdbc:mysql:loadbalance://db.example.test/pharmassist?sslMode=VERIFY_IDENTITY", "DB_URL_FORMAT"),
				Arguments.of("jdbc:h2:mem:test", "DB_URL_FORMAT"),
				Arguments.of(VALID_URL + "#fragment", "DB_URL_FORMAT"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "TLSv1", "TLSv1.1", "TLSv1.1,TLSv1.2", "SSLv3", "", "TLSv1.4" })
	void rejectsProtocolsOutsideTls12AndTls13(String protocols) {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_URL", VALID_URL + "&tlsVersions=" + protocols);
		assertRejected(variables, Map.of(), protocols.isEmpty() ? "DB_URL_PARAMETER" : "DB_URL_TLS", "DB_URL");
	}

	@ParameterizedTest
	@ValueSource(strings = { "TLSv1.2", "TLSv1.3", "TLSv1.2,TLSv1.3" })
	void acceptsOnlyTls12OrNewerInTheUrl(String protocols) {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_URL", VALID_URL + "&tlsVersions=" + protocols);
		try (ConfigurableApplicationContext context = start(variables, Map.of())) {
			assertThat(context.isActive()).isTrue();
			assertThat(BEANS_CREATED).hasValue(1);
		}
	}

	@ParameterizedTest
	@MethodSource("unsafeDatasourceOverrides")
	void rejectsDatasourceAndFlywayOverridesThatCouldBypassTheGuard(
			String property, String value, String rule, String expectedProperty) {
		assertRejected(stagingVariables(), Map.of(property, value), rule, expectedProperty);
	}

	static Stream<Arguments> unsafeDatasourceOverrides() {
		return Stream.of(
				Arguments.of("spring.datasource.url", "jdbc:mysql://other.example.test/db?sslMode=DISABLED"),
				Arguments.of("spring.datasource.hikari.jdbc-url", "jdbc:mysql://other.example.test/db?sslMode=DISABLED"),
				Arguments.of("spring.datasource.username", "unexpected-user"),
				Arguments.of("spring.datasource.password", "synthetic-override-secret"),
				Arguments.of("spring.datasource.hikari.username", "unexpected-user"),
				Arguments.of("spring.datasource.hikari.password", "synthetic-override-secret"),
				Arguments.of("spring.datasource.hikari.data-source-properties.sslMode", "DISABLED"),
				Arguments.of("spring.datasource.hikari.data-source-properties.ssl-mode", "PREFERRED"),
				Arguments.of("spring.datasource.hikari.data-source-properties.tlsVersions", "TLSv1.1"),
				Arguments.of("spring.datasource.hikari.data-source-properties.enabledTLSProtocols", "TLSv1"),
				Arguments.of("spring.datasource.hikari.data-source-properties.fallbackToSystemTrustStore", "true"),
				Arguments.of("spring.datasource.hikari.data-source-properties.trustCertificateKeyStoreUrl", "file:/unexpected.p12"),
				Arguments.of("spring.datasource.hikari.data-source-properties.useConfigs", "maxPerformance"),
				Arguments.of("spring.datasource.hikari.data-source-properties.socketFactory", "example.UnsafeFactory"),
				Arguments.of("spring.datasource.hikari.data-source-class-name", "example.UnsafeDataSource"),
				Arguments.of("spring.datasource.hikari.driver-class-name", "example.UnsafeDriver"),
				Arguments.of("spring.datasource.driver-class-name", "example.UnsafeDriver"),
				Arguments.of("spring.datasource.type", "example.UnsafeDataSource"),
				Arguments.of("spring.datasource.jndi-name", "java:comp/env/jdbc/unsafe"),
				Arguments.of("spring.datasource.hikari.data-source-j-n-d-i", "java:comp/env/jdbc/unsafe"),
				Arguments.of("spring.flyway.url", "jdbc:mysql://other.example.test/db?sslMode=DISABLED"),
				Arguments.of("spring.flyway.url", VALID_URL),
				Arguments.of("spring.flyway.user", "unexpected-migration-user"),
				Arguments.of("spring.flyway.user", "staging-user"),
				Arguments.of("spring.flyway.password", TEST_PASSWORD),
				Arguments.of("spring.flyway.password", "synthetic-override-secret"),
				Arguments.of("spring.flyway.driver-class-name", "com.mysql.cj.jdbc.Driver"),
				Arguments.of("spring.flyway.jdbc-properties.sslMode", "DISABLED"),
				Arguments.of("spring.jpa.properties.hibernate.connection.provider_class", "example.UnsafeProvider"),
				Arguments.of("spring.jpa.properties.hibernate.connection.url", "jdbc:mysql://other.example.test/db?sslMode=DISABLED"),
				Arguments.of("spring.jpa.properties.jakarta.persistence.jdbc.url", "jdbc:mysql://other.example.test/db?sslMode=DISABLED"),
				Arguments.of("spring.jpa.properties.hibernate.hikari.dataSource.url", "jdbc:mysql://other.example.test/db?sslMode=DISABLED"),
				Arguments.of("spring.jpa.properties.hibernate.multi_tenant_connection_provider", "example.UnsafeProvider"),
				Arguments.of("spring.jpa.properties.jakarta.persistence.jtaDataSource", "java:comp/env/jdbc/unsafe"),
				Arguments.of("spring.jpa.properties.jakarta.persistence.nonJtaDataSource", "java:comp/env/jdbc/unsafe"),
				Arguments.of("spring.jpa.properties.javax.persistence.jtaDataSource", "java:comp/env/jdbc/unsafe"),
				Arguments.of("spring.jpa.properties.javax.persistence.nonJtaDataSource", "java:comp/env/jdbc/unsafe"),
				Arguments.of("spring.jpa.properties.hibernate.c3p0.jdbcUrl", "jdbc:mysql://other.example.test/db?sslMode=DISABLED"),
				Arguments.of("spring.jpa.properties.hibernate.agroal.jdbcUrl", "jdbc:mysql://other.example.test/db?sslMode=DISABLED"),
				Arguments.of("spring.jpa.properties.hibernate.proxool.jndiName", "java:comp/env/jdbc/unsafe"))
				.map(arguments -> {
					Object[] values = arguments.get();
					String property = (String) values[0];
					String rule = property.startsWith("spring.flyway.") ? "FLYWAY_CONNECTION_OVERRIDE"
							: property.startsWith("spring.jpa.properties.") ? "JPA_CONNECTION_OVERRIDE"
							: property.contains("data-source-properties.") ? "DATASOURCE_TLS_PROPERTY"
							: "DATASOURCE_OVERRIDE";
					String expectedProperty = property.replace("spring.datasource.hikari.data-source-properties.", "")
							.replace("spring.jpa.properties.", "");
					if (property.equals("spring.datasource.hikari.data-source-j-n-d-i")) {
						expectedProperty = "spring.datasource.hikari.data-source-jndi";
					}
					else if (property.startsWith("spring.flyway.jdbc-properties.")) {
						expectedProperty = "spring.flyway.jdbc-properties";
					}
					return Arguments.of(property, values[1], rule, expectedProperty);
				});
	}

	@ParameterizedTest
	@ValueSource(strings = { "SPRING_DATASOURCE_HIKARI_DATA_SOURCE_PROPERTIES_SSLMODE",
			"SPRING_DATASOURCE_HIKARI_DATASOURCEPROPERTIES_SSLMODE" })
	void rejectsAnOsEnvironmentDatasourceOverride(String environmentVariable) {
		Map<String, Object> variables = stagingVariables();
		variables.put(environmentVariable, "DISABLED");
		assertRejected(variables, Map.of(), "DATASOURCE_TLS_PROPERTY", "sslmode");
	}

	@Test
	void canonicalOsTlsPropertyBindsToTheSecuredHikariDriverSetting() {
		Map<String, Object> variables = stagingVariables();
		variables.put("SPRING_DATASOURCE_HIKARI_DATASOURCEPROPERTIES_SSLMODE", "VERIFY_IDENTITY");
		try (ConfigurableApplicationContext context = start(variables, Map.of())) {
			HikariConfig configuration = Binder.get(context.getEnvironment())
					.bind("spring.datasource.hikari", Bindable.of(HikariConfig.class)).get();
			assertThat(configuration.getDataSourceProperties().getProperty("sslMode")).isEqualTo("VERIFY_IDENTITY");
			assertThat(configuration.getJdbcUrl()).isEqualTo(VALID_URL);
			assertThat(BEANS_CREATED).hasValue(1);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "trustManagerFactoryProvider", "keyStoreProvider", "keyManagerFactoryProvider",
			"fipsCompliantJsse", "password1", "password2", "password3" })
	void rejectsSecurityProviderOverridesAndMfaSecretsInBothJdbcConfigurationLocations(String property) {
		String value = property.equals("fipsCompliantJsse") ? "true" : "synthetic-override-secret";
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_URL", VALID_URL + "&" + property + "=" + value);
		assertRejected(variables, Map.of(), "DB_URL_PARAMETER", "DB_URL");
		assertRejected(stagingVariables(),
				Map.of("spring.datasource.hikari.data-source-properties." + property, value),
				"DATASOURCE_TLS_PROPERTY", property);
	}

	@Test
	void stagingLoadsTheSharedApplicationPropertiesIncludingSpringSession() {
		// SCRUM-132: a comment directly after `#---` made the whole file local-only, so staging lost it.
		try (ConfigurableApplicationContext context = start(stagingVariables(), Map.of())) {
			assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("staging");
			assertThat(context.getEnvironment().getProperty("spring.session.jdbc.table-name")).isEqualTo("spring_session");
			assertThat(context.getEnvironment().getProperty("spring.session.jdbc.flush-mode")).isEqualTo("immediate");
		}
	}

	@Test
	void unexpectedBindingFailuresReportTheirTypeWithoutLeakingTheRejectedValue() {
		assertRejected(stagingVariables(),
				Map.of("spring.datasource.hikari.data-source-properties", "synthetic-override-secret"),
				"CONFIGURATION_ERROR", "BindException");
	}

	@Test
	void rejectsHikariExternalConfigurationFilesBeforeAnyBeanIsCreated() {
		String previous = System.getProperty("hikaricp.configurationFile");
		try {
			System.setProperty("hikaricp.configurationFile", temporaryDirectory.resolve("unsafe.properties").toString());
			assertRejected(stagingVariables(), Map.of(), "HIKARI_EXTERNAL_CONFIGURATION", "hikaricp.configurationFile");
		}
		finally {
			if (previous == null) {
				System.clearProperty("hikaricp.configurationFile");
			}
			else {
				System.setProperty("hikaricp.configurationFile", previous);
			}
		}
	}

	@Test
	void hikariConfigurationDebugLoggingCannotExposeDriverSecrets() {
		try (ConfigurableApplicationContext context = start(stagingVariables(),
				Map.of("logging.level.com.zaxxer.hikari.HikariConfig", "DEBUG"))) {
			assertThat(context.getEnvironment().getProperty("logging.level.com.zaxxer.hikari.HikariConfig"))
					.isEqualTo("INFO");
			assertThat(LoggingSystem.get(context.getClassLoader())
					.getLoggerConfiguration("com.zaxxer.hikari.HikariConfig").getEffectiveLevel()).isEqualTo(LogLevel.INFO);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "invalid user", " staging-user", "staging-user ", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" })
	void rejectsInvalidMysqlAccountNames(String username) {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_USERNAME", username);
		assertRejected(variables, Map.of(), "DB_USERNAME", "DB_USERNAME");
	}

	@ParameterizedTest
	@ValueSource(strings = { "characterEncoding=not-a-real-character-encoding", "connectionTimeZone=Invalid/Timezone" })
	void rejectsInvalidUrlEncodingAndTimeZoneValues(String parameter) {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_URL", VALID_URL + "&" + parameter);
		assertRejected(variables, Map.of(), "DB_URL_PARAMETER", "DB_URL");
	}

	@Test
	void acceptsValidConfigurationAndPinsTheEffectiveTransportAndCleanPolicy() {
		try (ConfigurableApplicationContext context = start(stagingVariables(), Map.of())) {
			var environment = context.getEnvironment();
			assertThat(environment.getProperty("spring.datasource.url")).isEqualTo(VALID_URL);
			assertThat(environment.getProperty("spring.datasource.hikari.data-source-properties.sslMode"))
					.isEqualTo("VERIFY_IDENTITY");
			assertThat(environment.getProperty("spring.datasource.hikari.data-source-properties.tlsVersions"))
					.isEqualTo("TLSv1.2,TLSv1.3");
			assertThat(environment.getProperty("spring.datasource.hikari.data-source-properties.fallbackToSystemTrustStore"))
					.isEqualTo("false");
			assertThat(environment.getProperty("spring.datasource.hikari.data-source-properties.trustCertificateKeyStoreUrl"))
					.isEqualTo(truststore.toUri().toString());
			assertThat(environment.getProperty("spring.flyway.clean-disabled", Boolean.class)).isTrue();
			assertThat(BEANS_CREATED).hasValue(1);
			assertThat(environment.getPropertySources()).noneMatch(source -> source.getName().contains(".env"));
			HikariConfig configuration = Binder.get(context.getEnvironment())
					.bind("spring.datasource.hikari", Bindable.of(HikariConfig.class)).get();
			assertThat(configuration.getDataSourceProperties().getProperty("sslMode")).isEqualTo("VERIFY_IDENTITY");
			assertThat(configuration.getDataSourceProperties().getProperty("tlsVersions")).isEqualTo("TLSv1.2,TLSv1.3");
			assertThat(configuration.getDataSourceProperties().getProperty("fallbackToSystemTrustStore")).isEqualTo("false");
			assertThat(configuration.getDataSourceProperties().getProperty("trustCertificateKeyStoreUrl"))
					.isEqualTo(truststore.toUri().toString());
			assertThat(configuration.getDataSourceProperties().getProperty("trustCertificateKeyStorePassword"))
					.isEqualTo(TRUSTSTORE_PASSWORD);
			assertThat(configuration.getDataSourceProperties().getProperty("trustCertificateKeyStoreType")).isEqualTo("PKCS12");
		}
	}

	@Test
	void benignJpaAndJdbcTuningStillReachesTheApplicationConfiguration() {
		Map<String, Object> variables = stagingVariables();
		String url = VALID_URL + "&characterEncoding=UTF-8&connectionTimeZone=UTC"
				+ "&tcpKeepAlive=true&cachePrepStmts=true&prepStmtCacheSize=250&passwordCharacterEncoding=UTF-8";
		variables.put("DB_URL", url);
		Map<String, Object> tuning = Map.of(
				"spring.jpa.properties.hibernate.jdbc.batch_size", "32",
				"spring.jpa.properties.hibernate.order_inserts", "true",
				"spring.jpa.properties.hibernate.order_updates", "true",
				"spring.jpa.properties.hibernate.format_sql", "true",
				"spring.datasource.hikari.data-source-properties.tcpKeepAlive", "true",
				"spring.datasource.hikari.data-source-properties.cachePrepStmts", "true",
				"spring.datasource.hikari.data-source-properties.prepStmtCacheSize", "250",
				"spring.datasource.hikari.data-source-properties.passwordCharacterEncoding", "UTF-8");
		try (ConfigurableApplicationContext context = start(variables, tuning)) {
			assertThat(context.getEnvironment().getProperty("spring.datasource.url")).isEqualTo(url);
			HikariConfig configuration = Binder.get(context.getEnvironment())
					.bind("spring.datasource.hikari", Bindable.of(HikariConfig.class)).get();
			assertThat(configuration.getDataSourceProperties().getProperty("tcpKeepAlive")).isEqualTo("true");
			assertThat(configuration.getDataSourceProperties().getProperty("cachePrepStmts")).isEqualTo("true");
			assertThat(configuration.getDataSourceProperties().getProperty("prepStmtCacheSize")).isEqualTo("250");
			tuning.forEach((key, value) -> assertThat(context.getEnvironment().getProperty(key)).isEqualTo(value));
			assertThat(BEANS_CREATED).hasValue(1);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "*", "https://*.example.test", "https://example.test,*", "null", "example.test",
			"ftp://example.test", "https://example.test/path", "https://user:synthetic-url-secret@example.test",
			"https://example.test?query=true", "https://example.test,", "https://example.test#fragment" })
	void rejectsWildcardsAndInvalidCorsOrigins(String origins) {
		Map<String, Object> variables = stagingVariables();
		variables.put("PHARMASSIST_CORS_ALLOWED_ORIGINS", origins);
		assertRejected(variables, Map.of(), "CORS_ORIGINS", "PHARMASSIST_CORS_ALLOWED_ORIGINS");
	}

	@Test
	void rejectsCorsPropertyOverrides() {
		assertRejected(stagingVariables(), Map.of("pharmassist.cors.allowed-origins", "*"),
				"DATASOURCE_OVERRIDE", "pharmassist.cors.allowed-origins");
	}

	@Test
	void rejectsMissingTruststoreWithoutDisclosingItsValue() {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_TRUSTSTORE_URL", temporaryDirectory.resolve("missing.p12").toUri().toString());
		assertRejected(variables, Map.of(), "TRUSTSTORE_MISSING", "DB_TRUSTSTORE_URL");
	}

	@Test
	void rejectsRemoteTruststores() {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_TRUSTSTORE_URL", "https://example.test/truststore.p12");
		assertRejected(variables, Map.of(), "TRUSTSTORE_LOCATION", "DB_TRUSTSTORE_URL");
	}

	@Test
	void rejectsAnIncorrectTruststorePasswordWithoutDisclosingIt() {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_TRUSTSTORE_PASSWORD", "synthetic-override-secret");
		assertRejected(variables, Map.of(), "TRUSTSTORE_PASSWORD", "DB_TRUSTSTORE_PASSWORD");
	}

	@ParameterizedTest
	@ValueSource(strings = { "JKS", "", "PKCS12 " })
	void rejectsUnsupportedTruststoreTypes(String type) {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_TRUSTSTORE_TYPE", type);
		assertRejected(variables, Map.of(), "TRUSTSTORE_TYPE", "DB_TRUSTSTORE_TYPE");
	}

	@Test
	void rejectsMalformedTruststoreFiles() throws Exception {
		Files.writeString(truststore, "not a PKCS12 truststore");
		assertRejected(stagingVariables(), Map.of(), "TRUSTSTORE_FORMAT", "DB_TRUSTSTORE_URL");
	}

	@Test
	void flywayCleanCannotBeEnabledByAnOverride() {
		assertRejected(stagingVariables(), Map.of("spring.flyway.clean-disabled", "false"),
				"FLYWAY_CLEAN", "spring.flyway.clean-disabled");
	}

	@Test
	void stagingCannotActivateTheLocalDefaultProfile() {
		Map<String, Object> variables = stagingVariables();
		variables.put("SPRING_PROFILES_ACTIVE", "staging,default");
		assertRejected(variables, Map.of(), "PROFILE_POLICY");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "default", "local", "prod", "Staging", "staging,local", "staging,default", "staging,prod" })
	void cloudRuntimeRejectsEveryProfileSelectionExceptExplicitStaging(String profile) {
		Map<String, Object> variables = stagingVariables();
		if (profile == null) {
			variables.remove("SPRING_PROFILES_ACTIVE");
		}
		else {
			variables.put("SPRING_PROFILES_ACTIVE", profile);
		}
		assertRejected(variables, Map.of("spring.config.import", ""), true, "PROFILE_POLICY");
	}

	@Test
	void cloudRuntimeRequiresAnExplicitActiveProfileEvenWhenDefaultProfileIsStaging() {
		Map<String, Object> variables = stagingVariables();
		variables.remove("SPRING_PROFILES_ACTIVE");
		assertRejected(variables, Map.of("spring.profiles.default", "staging"), true, "PROFILE_POLICY");
	}

	@Test
	void cloudRuntimeAcceptsExplicitStagingWithTheFullTlsConfiguration() {
		try (ConfigurableApplicationContext context = start(cloudRuntimeVariables(), Map.of(), true)) {
			assertThat(context.isActive()).isTrue();
			assertThat(context.getEnvironment().getProperty("spring.datasource.hikari.data-source-properties.sslMode"))
					.isEqualTo("VERIFY_IDENTITY");
			assertThat(context.getEnvironment().getProperty("spring.flyway.enabled")).isEqualTo("false");
			assertThat(context.getEnvironment().getProperty("spring.datasource.username")).isEqualTo("pharmassist_app");
			assertThat(BEANS_CREATED).hasValue(1);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "root", "admin", "pharmassist_migrator", "staging-user" })
	void cloudRuntimeRejectsAdminMigratorAndOtherAccountsBeforeAnyBeanIsCreated(String username) {
		Map<String, Object> variables = cloudRuntimeVariables();
		variables.put("DB_USERNAME", username);
		assertRejected(variables, Map.of(), true, "CLOUD_RUNTIME_ACCOUNT", "DB_USERNAME");
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "true", "", "not-a-boolean" })
	void cloudRuntimeRequiresAnExplicitFalseFlywaySettingBeforeAnyBeanIsCreated(String enabled) {
		Map<String, Object> variables = cloudRuntimeVariables();
		if (enabled == null) {
			variables.remove("SPRING_FLYWAY_ENABLED");
		}
		else {
			variables.put("SPRING_FLYWAY_ENABLED", enabled);
		}
		assertRejected(variables, Map.of(), true, "CLOUD_RUNTIME_FLYWAY", "SPRING_FLYWAY_ENABLED");
	}

	@Test
	void cloudRuntimeRejectsAPropertyOverrideThatReenablesFlyway() {
		assertRejected(cloudRuntimeVariables(), Map.of("spring.flyway.enabled", "true"),
				true, "CLOUD_RUNTIME_FLYWAY", "SPRING_FLYWAY_ENABLED");
	}

	@Test
	void aNonWebBackendContextCannotClaimTheDedicatedMigratorIdentityUsingProperties() {
		Map<String, Object> variables = cloudRuntimeVariables();
		variables.put("DB_USERNAME", "pharmassist_migrator");
		variables.put("PHARMASSIST_RUNTIME", "migration");
		assertRejected(variables, Map.of("spring.main.web-application-type", "none", "pharmassist.runtime", "migration"),
				true, "CLOUD_RUNTIME_ACCOUNT", "DB_USERNAME");
	}

	@Test
	void cloudIdentityChecksPreserveExistingTlsFailurePriority() {
		Map<String, Object> variables = cloudRuntimeVariables();
		variables.put("DB_USERNAME", "root");
		variables.put("DB_URL", VALID_URL.replace("VERIFY_IDENTITY", "DISABLED"));
		assertRejected(variables, Map.of(), true, "DB_URL_TLS", "DB_URL");
	}

	@ParameterizedTest
	@ValueSource(ints = { 32, 64 })
	void acceptsARandomRateLimitKeyOfAtLeast32Bytes(int length) {
		Map<String, Object> variables = stagingVariables();
		variables.put("PHARMASSIST_RATE_LIMIT_HMAC_KEY", randomKey(length));
		try (ConfigurableApplicationContext context = start(variables, Map.of())) {
			assertThat(BEANS_CREATED).hasValue(1);
		}
		try (ConfigurableApplicationContext context = start(cloudRuntimeVariables(), Map.of(), true)) {
			assertThat(BEANS_CREATED).hasValue(2);
		}
	}

	@ParameterizedTest
	@MethodSource("invalidRateLimitKeys")
	void rejectsAMalformedShortOrNonRandomRateLimitKeyWithoutExposingIt(String key) {
		rejectedValues.add(key.strip());
		Map<String, Object> variables = stagingVariables();
		variables.put("PHARMASSIST_RATE_LIMIT_HMAC_KEY", key);
		assertRejected(variables, Map.of(), "RATE_LIMIT_KEY", "PHARMASSIST_RATE_LIMIT_HMAC_KEY");
	}

	static Stream<String> invalidRateLimitKeys() {
		byte[] patterned = new byte[32];
		for (int index = 0; index < patterned.length; index++) {
			patterned[index] = (byte) (index % 8);
		}
		return Stream.of(
				// The .env.example placeholder must never pass as a key.
				"replace-with-base64-of-32-random-bytes",
				"not base64 at all!",
				" " + randomKey(32),
				randomKey(32).replace('+', '-').replace('/', '_') + "-_",
				randomKey(31),
				randomKey(16),
				Base64.getEncoder().encodeToString(new byte[32]),
				Base64.getEncoder().encodeToString(patterned));
	}

	@Test
	void cloudRuntimeRequiresTheRateLimitKeyBeforeAnyBeanIsCreated() {
		Map<String, Object> variables = cloudRuntimeVariables();
		variables.remove("PHARMASSIST_RATE_LIMIT_HMAC_KEY");
		assertRejected(variables, Map.of(), true, "REQUIRED_VARIABLE", "PHARMASSIST_RATE_LIMIT_HMAC_KEY");
	}

	@ParameterizedTest
	@ValueSource(strings = { "absent", "invalid" })
	void migrationContextNeitherRequiresNorValidatesTheRateLimitKey(String state) {
		for (boolean cloudRuntime : new boolean[] { false, true }) {
			Map<String, Object> variables = stagingVariables();
			variables.put("DB_USERNAME", "pharmassist_migrator");
			if (state.equals("absent")) {
				variables.remove("PHARMASSIST_RATE_LIMIT_HMAC_KEY");
			}
			else {
				variables.put("PHARMASSIST_RATE_LIMIT_HMAC_KEY", "not base64 at all!");
			}
			BEANS_CREATED.set(0);
			try (ConfigurableApplicationContext context = start(variables, Map.of(), cloudRuntime, true)) {
				assertThat(context).isExactlyInstanceOf(MigrationApplication.MigrationContext.class);
				assertThat(BEANS_CREATED).hasValue(1);
			}
		}
	}

	@ParameterizedTest
    @ValueSource(strings = {
        "PHARMASSIST_TCKN_ENCRYPTION_KEY",
        "PHARMASSIST_TCKN_LOOKUP_HMAC_KEY"
    })
    void cloudRuntimeRequiresTcknKeysBeforeAnyBeanIsCreated(String variable) {
        Map<String, Object> variables = cloudRuntimeVariables();
        variables.remove(variable);

        assertRejected(variables, Map.of(), true,
                "REQUIRED_VARIABLE", variable);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "PHARMASSIST_TCKN_ENCRYPTION_KEY",
        "PHARMASSIST_TCKN_LOOKUP_HMAC_KEY"
    })
    void rejectsInvalidTcknKeysWithoutExposingThem(String variable) {
        for (String key : new String[] {
                "synthetic-invalid-tckn-key!!!",
                randomKey(31),
                randomKey(33),
                Base64.getEncoder().encodeToString(new byte[32])
        }) {
            rejectedValues.add(key);

            Map<String, Object> variables = stagingVariables();
            variables.put(variable, key);

            assertRejected(variables, Map.of(),
                    "TCKN_KEY", variable);
        }
    }

    @Test
    void rejectsIdenticalTcknKeysBeforeAnyBeanIsCreated() {
        Map<String, Object> variables = cloudRuntimeVariables();

        variables.put("PHARMASSIST_TCKN_LOOKUP_HMAC_KEY",
                tcknEncryptionKey);

        assertRejected(variables, Map.of(), true,
                "TCKN_KEY", "independent");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "PHARMASSIST_TCKN_ENCRYPTION_KEY",
        "PHARMASSIST_TCKN_LOOKUP_HMAC_KEY"
    })
    void rejectsTcknKeyReusedFromRateLimiting(String variable) {
        Map<String, Object> variables = cloudRuntimeVariables();

        variables.put(variable, rateLimitKey);

        assertRejected(variables, Map.of(), true,
                "TCKN_KEY", "independent");
    }

    @ParameterizedTest
    @ValueSource(strings = { "absent", "invalid" })
    void migrationContextDoesNotRequireTcknKeys(String state) {
        for (boolean cloudRuntime : new boolean[] { false, true }) {
            Map<String, Object> variables = stagingVariables();

            variables.put("DB_USERNAME", "pharmassist_migrator");

            for (String variable : new String[] {
                    "PHARMASSIST_TCKN_ENCRYPTION_KEY",
                    "PHARMASSIST_TCKN_LOOKUP_HMAC_KEY",
                    "PHARMASSIST_RATE_LIMIT_HMAC_KEY"
            }) {
                if (state.equals("absent")) {
                    variables.remove(variable);
                }
                else {
                    variables.put(variable, "invalid synthetic key!");
                }
            }

            BEANS_CREATED.set(0);

            try (ConfigurableApplicationContext context =
                    start(variables, Map.of(), cloudRuntime, true)) {
                assertThat(context).isExactlyInstanceOf(
                        MigrationApplication.MigrationContext.class);
                assertThat(BEANS_CREATED).hasValue(1);
            }
        }
    }

	private static String randomKey(int length) {
		byte[] key = new byte[length];
		new SecureRandom().nextBytes(key);
		return Base64.getEncoder().encodeToString(key);
	}

	@Test
	void dedicatedCloudMigrationContextAcceptsOnlyItsMigratorAccountWithTheExistingTlsPolicy() {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_USERNAME", "pharmassist_migrator");
		try (ConfigurableApplicationContext context = start(variables, Map.of(), true, true)) {
			assertThat(context).isExactlyInstanceOf(MigrationApplication.MigrationContext.class);
			assertThat(context.getEnvironment().getProperty("spring.datasource.username")).isEqualTo("pharmassist_migrator");
			assertThat(context.getEnvironment().getProperty("spring.datasource.hikari.data-source-properties.sslMode"))
					.isEqualTo("VERIFY_IDENTITY");
			assertThat(context.getEnvironment().getProperty("spring.flyway.clean-disabled", Boolean.class)).isTrue();
			assertThat(BEANS_CREATED).hasValue(1);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "root", "admin", "pharmassist_app", "staging-user" })
	void dedicatedCloudMigrationContextRejectsEveryOtherAccount(String username) {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_USERNAME", username);
		assertRejected(variables, Map.of(), true, true, "CLOUD_MIGRATOR_ACCOUNT", "DB_USERNAME");
	}

	@Test
	void dedicatedMigrationContextStillRejectsSeparateFlywayCredentials() {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_USERNAME", "pharmassist_migrator");
		assertRejected(variables, Map.of("spring.flyway.user", "root"), true, true,
				"FLYWAY_CONNECTION_OVERRIDE", "spring.flyway.user");
	}

	@Test
	void dedicatedMigrationContextStillRejectsInsecureTlsBeforeAnyBeanIsCreated() {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_USERNAME", "pharmassist_migrator");
		variables.put("DB_URL", VALID_URL.replace("VERIFY_IDENTITY", "DISABLED"));
		assertRejected(variables, Map.of(), true, true, "DB_URL_TLS", "DB_URL");
	}

	@Test
	void migrationLauncherRejectsCommandLineArgumentsWithoutCreatingAnyContext() {
		assertThatThrownBy(() -> MigrationApplication.main(new String[] { "--spring.main.web-application-type=servlet" }))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("[MIGRATION_ARGUMENTS]")
				.satisfies(this::assertNoSecrets);
		assertThat(BEANS_CREATED).hasValue(0);
	}

	@Test
	void cloudRuntimeCannotBeChangedToLocalUsingEnvironmentOrApplicationProperties() {
		Map<String, Object> variables = stagingVariables();
		variables.put("SPRING_PROFILES_ACTIVE", "local");
		variables.put("PHARMASSIST_RUNTIME", "local");
		assertRejected(variables, Map.of("pharmassist.runtime", "local", "spring.config.import", ""),
				true, "PROFILE_POLICY");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "prod", "Staging", "staging,local", "default,local" })
	void directMavenStillRejectsUnknownBlankOrCombinedProfileSelections(String profile) {
		Map<String, Object> variables = stagingVariables();
		variables.put("SPRING_PROFILES_ACTIVE", profile);
		assertRejected(variables, Map.of("spring.config.import", ""), "PROFILE_POLICY");
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void springRejectsWhitespaceOnlyProfileSelectionBeforeTheInitializerRuns(boolean cloudRuntime) {
		Map<String, Object> variables = stagingVariables();
		variables.put("SPRING_PROFILES_ACTIVE", "   ");
		assertThatThrownBy(() -> {
			try (var ignored = start(variables, Map.of("spring.config.import", ""), cloudRuntime)) {
				// A context must never be created for an invalid Spring profile binding.
			}
		}).isInstanceOf(BindException.class)
				.hasMessageContaining("spring.profiles.active")
				.satisfies(this::assertNoSecrets);
		assertThat(BEANS_CREATED).hasValue(0);
	}

	@Test
	void stagingRejectsAnExplicitImportOfAnExistingDotenvBeforeAnyBeanIsCreated() throws Exception {
		Path dotenv = temporaryDirectory.resolve(".env");
		Files.writeString(dotenv, "DOTENV_ONLY_MARKER=synthetic-test-value\n");
		assertRejected(stagingVariables(),
				Map.of("spring.config.import", "optional:" + dotenv.toUri() + "[.properties]"), "DOTENV_IMPORT", ".env");
	}

	@ParameterizedTest
	@MethodSource("portOverrides")
	void supportsPortAndPreservesServerPortPrecedence(String port, String serverPort, int expected) {
		Map<String, Object> variables = stagingVariables();
		if (port != null) {
			variables.put("PORT", port);
		}
		if (serverPort != null) {
			variables.put("SERVER_PORT", serverPort);
		}
		try (ConfigurableApplicationContext context = start(variables, Map.of())) {
			assertThat(context.getEnvironment().getProperty("server.port", Integer.class)).isEqualTo(expected);
		}
	}

	static Stream<Arguments> portOverrides() {
		return Stream.of(Arguments.of(null, null, 8080), Arguments.of("9090", null, 9090),
				Arguments.of(null, "8181", 8181), Arguments.of("9090", "8181", 8181));
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "default", "local" })
	void localProfilesRetainDefaultsAndIgnoreAnAmbientPlatformPort(String profile) {
		Map<String, Object> variables = new HashMap<>();
		variables.put("DB_PASSWORD", TEST_PASSWORD);
		variables.put("PORT", "9090");
		if (profile != null) {
			variables.put("SPRING_PROFILES_ACTIVE", profile);
		}
		// Do not read a developer's real .env during an isolated configuration test.
		try (ConfigurableApplicationContext context = start(variables, Map.of("spring.config.import", ""))) {
			var environment = context.getEnvironment();
			assertThat(environment.getProperty("spring.datasource.url"))
					.isEqualTo("jdbc:mysql://localhost:3307/pharmassist");
			assertThat(environment.getProperty("spring.datasource.username")).isEqualTo("pharmassist");
			assertThat(environment.getProperty("pharmassist.cors.allowed-origins"))
					.isEqualTo("http://localhost:8081,http://localhost:19006");
			assertThat(environment.getProperty("server.port", Integer.class)).isEqualTo(8080);
			assertThat(BEANS_CREATED).hasValue(1);
		}
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "default", "local" })
	void localProfilesKeepTheExistingServerPortOverride(String profile) {
		Map<String, Object> variables = new HashMap<>();
		variables.put("DB_PASSWORD", TEST_PASSWORD);
		variables.put("PORT", "9090");
		variables.put("SERVER_PORT", "8181");
		if (profile != null) {
			variables.put("SPRING_PROFILES_ACTIVE", profile);
		}
		try (ConfigurableApplicationContext context = start(variables, Map.of("spring.config.import", ""))) {
			assertThat(context.getEnvironment().getProperty("server.port", Integer.class)).isEqualTo(8181);
			assertThat(BEANS_CREATED).hasValue(1);
		}
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "default", "local" })
	void localProfilesConditionallyImportDotenvAndRealEnvironmentVariablesStillWin(String profile) throws Exception {
		Path dotenv = temporaryDirectory.resolve(".env");
		Files.writeString(dotenv, "DOTENV_ONLY_MARKER=synthetic-local-fixture\n"
				+ "DB_USERNAME=dotenv-user\nDB_PASSWORD=" + TEST_PASSWORD + "\n");
		String productionProperties = new ClassPathResource("application.properties")
				.getContentAsString(StandardCharsets.UTF_8);
		String localImport = "spring.config.import=optional:file:.env[.properties]";
		assertThat(productionProperties).contains(localImport);
		Path isolatedConfiguration = temporaryDirectory.resolve("application.properties");
		// Change only the import location in the production ConfigData documents.
		Files.writeString(isolatedConfiguration, productionProperties.replace(localImport,
				"spring.config.import=optional:" + dotenv.toUri() + "[.properties]"));
		Map<String, Object> variables = new HashMap<>();
		variables.put("DB_USERNAME", "environment-user");
		if (profile != null) {
			variables.put("SPRING_PROFILES_ACTIVE", profile);
		}
		try (ConfigurableApplicationContext context = start(variables,
				Map.of("spring.config.location", isolatedConfiguration.toUri().toString()))) {
			assertThat(context.getEnvironment().getProperty("DOTENV_ONLY_MARKER")).isEqualTo("synthetic-local-fixture");
			assertThat(context.getEnvironment().getProperty("spring.datasource.password")).isEqualTo(TEST_PASSWORD);
			assertThat(context.getEnvironment().getProperty("spring.datasource.username")).isEqualTo("environment-user");
			assertThat(context.getEnvironment().getPropertySources()).anyMatch(source -> source.getName().contains(".env"));
			assertThat(BEANS_CREATED).hasValue(1);
		}
	}

	@Test
	void localProfileStillAcceptsItsExistingMysqlConnectionConfiguration() {
		Map<String, Object> variables = new HashMap<>();
		variables.put("DB_URL", "jdbc:mysql://localhost:3307/local_smoke?sslMode=DISABLED");
		variables.put("DB_USERNAME", "local-user");
		variables.put("DB_PASSWORD", TEST_PASSWORD);
		try (ConfigurableApplicationContext context = start(variables, Map.of("spring.config.import", ""))) {
			assertThat(context.getEnvironment().getProperty("spring.datasource.url"))
					.isEqualTo(variables.get("DB_URL"));
			assertThat(context.getEnvironment().getProperty("spring.datasource.username")).isEqualTo("local-user");
			assertThat(BEANS_CREATED).hasValue(1);
		}
	}

	private Map<String, Object> stagingVariables() {
		Map<String, Object> variables = new HashMap<>();
		variables.put("SPRING_PROFILES_ACTIVE", "staging");
		variables.put("DB_URL", VALID_URL);
		variables.put("DB_USERNAME", "staging-user");
		variables.put("DB_PASSWORD", TEST_PASSWORD);
		variables.put("PHARMASSIST_CORS_ALLOWED_ORIGINS", "https://app.example.test");
		variables.put("DB_TRUSTSTORE_URL", truststore.toUri().toString());
		variables.put("DB_TRUSTSTORE_PASSWORD", TRUSTSTORE_PASSWORD);
		variables.put("PHARMASSIST_RATE_LIMIT_HMAC_KEY", rateLimitKey);
		variables.put("PHARMASSIST_TCKN_ENCRYPTION_KEY", tcknEncryptionKey);
		variables.put("PHARMASSIST_TCKN_LOOKUP_HMAC_KEY", tcknLookupKey);
		return variables;
	}

	private Map<String, Object> cloudRuntimeVariables() {
		Map<String, Object> variables = stagingVariables();
		variables.put("DB_USERNAME", "pharmassist_app");
		variables.put("SPRING_FLYWAY_ENABLED", "false");
		return variables;
	}

	private ConfigurableApplicationContext start(Map<String, Object> variables, Map<String, Object> overrides) {
		return start(variables, overrides, false);
	}

	private ConfigurableApplicationContext start(
			Map<String, Object> variables, Map<String, Object> overrides, boolean cloudRuntime) {
		return start(variables, overrides, cloudRuntime, false);
	}

	private ConfigurableApplicationContext start(Map<String, Object> variables, Map<String, Object> overrides,
			boolean cloudRuntime, boolean migrationContext) {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
		environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
		// Boot's Binder selects OS-environment name mapping from this standard source name.
		environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource(
				StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables));
		Map<String, Object> settings = new HashMap<>();
		settings.put("spring.config.location", "classpath:/");
		settings.put("logging.level.root", "OFF");
		settings.putAll(overrides);
		environment.getPropertySources().addFirst(new MapPropertySource("testOverrides", settings));
		SpringApplication application = new SpringApplication(ProbeConfiguration.class);
		if (migrationContext) {
			application.setApplicationContextFactory(type -> {
				try {
					// Production keeps construction private to its launcher. Tests exercise
					// the same concrete context identity without starting the migration job.
					var constructor = MigrationApplication.MigrationContext.class.getDeclaredConstructor();
					constructor.setAccessible(true);
					return constructor.newInstance();
				}
				catch (ReflectiveOperationException exception) {
					throw new IllegalStateException("Cannot create the dedicated migration test context");
				}
			});
		}
		application.setEnvironment(environment);
		application.setWebApplicationType(WebApplicationType.NONE);
		application.setBannerMode(Banner.Mode.OFF);
		application.setLogStartupInfo(false);
		application.setRegisterShutdownHook(false);
		if (cloudRuntime) {
			application.addInitializers(new StagingConfigurationInitializer(true));
		}
		return application.run();
	}

	private void assertRejected(Map<String, Object> variables, Map<String, Object> overrides,
			String expectedRule, String... expectedNames) {
		assertRejected(variables, overrides, false, expectedRule, expectedNames);
	}

	private void assertRejected(Map<String, Object> variables, Map<String, Object> overrides,
			boolean cloudRuntime, String expectedRule, String... expectedNames) {
		assertRejected(variables, overrides, cloudRuntime, false, expectedRule, expectedNames);
	}

	private void assertRejected(Map<String, Object> variables, Map<String, Object> overrides,
			boolean cloudRuntime, boolean migrationContext, String expectedRule, String... expectedNames) {
		assertThatThrownBy(() -> {
			try (var ignored = start(variables, overrides, cloudRuntime, migrationContext)) {
				// Close a context if validation unexpectedly allows it to start.
			}
		}).satisfies(failure -> {
			assertThat(failure.getMessage()).contains("Invalid deployment configuration [" + expectedRule + "]:");
			for (String expectedName : expectedNames) {
				assertThat(failure.getMessage()).containsIgnoringCase(expectedName);
			}
			assertNoSecrets(failure);
		});
		assertThat(BEANS_CREATED).hasValue(0);
	}

	private void assertNoSecrets(Throwable failure) {
		StringWriter trace = new StringWriter();
		failure.printStackTrace(new PrintWriter(trace));
		assertThat(trace.toString())
				.doesNotContain(TEST_PASSWORD, TRUSTSTORE_PASSWORD, "synthetic-override-secret", "synthetic-url-secret", rateLimitKey, tcknEncryptionKey, tcknLookupKey);
		for (String rejected : rejectedValues) {
			assertThat(trace.toString()).doesNotContain(rejected);
		}
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class ProbeConfiguration {
		@Bean
		Object startupProbe() {
			BEANS_CREATED.incrementAndGet();
			return new Object();
		}
	}
}
