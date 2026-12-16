package com.pharmassist.backend.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.context.support.DynamicPropertyRegistrarBeanInitializer;

/**
 * Exercises the M1 test-database gate without any real database. Every negative case asserts the
 * connection verifier was never invoked, i.e. the target was rejected before a connection attempt.
 */
class TestDatabaseIsolationTest {

	private static final String TRUSTSTORE_PASSWORD = "synthetic-isolation-truststore-secret";
	private static final String DB_PASSWORD = "synthetic-isolation-db-secret";
	private static final String NONCE = "0123456789abcdef0123456789abcdef";
	private static final String SERVER_UUID = "a261917f-f2f9-11f1-8eb0-e6f2bd2328a2";
	private static final String SCHEMA = "pharmassist_test_m1gate01";
	private static final String URL = "jdbc:mysql://127.0.0.1:3399/" + SCHEMA + "?sslMode=VERIFY_IDENTITY";
	private static final String AZURE_URL = "jdbc:mysql://example-server.mysql.database.azure.com:3306/"
			+ SCHEMA + "?sslMode=VERIFY_IDENTITY";

	@TempDir
	static Path keys;

	private static Path truststore;
	private static Path otherTruststore;
	private static String truststoreSha256;
	private static String caSha256;

	@TempDir
	Path work;

	private final AtomicInteger connections = new AtomicInteger();
	private final AtomicReference<Properties> driverSeen = new AtomicReference<>();
	private final AtomicReference<Properties> driverPassed = new AtomicReference<>();

	@BeforeAll
	static void createSyntheticCaTruststores() throws Exception {
		truststore = trustOnlyCa("PharmAssist isolated test " + NONCE, "fixture");
		otherTruststore = trustOnlyCa("Unrelated synthetic root", "other");
		truststoreSha256 = TestDatabaseIsolation.sha256(Files.readAllBytes(truststore));
		KeyStore store = KeyStore.getInstance("PKCS12");
		try (InputStream input = Files.newInputStream(truststore)) {
			store.load(input, TRUSTSTORE_PASSWORD.toCharArray());
		}
		X509Certificate certificate = (X509Certificate) store.getCertificate(store.aliases().nextElement());
		caSha256 = TestDatabaseIsolation.sha256(certificate.getEncoded());
	}

	@BeforeEach
	void resetVerifier() {
		connections.set(0);
		driverSeen.set(null);
	}

	@Test
	void validDisposableFixtureIsVerifiedOnceAndPinnedBeforeRefresh() throws Exception {
		GenericApplicationContext context = context(variables(manifest(Map.of())), Map.of());
		gate().initialize(context);
		assertThat(connections).hasValue(1);
		assertThat(driverSeen.get().getProperty("sslMode")).isEqualTo("VERIFY_IDENTITY");
		assertThat(driverSeen.get().getProperty("fallbackToSystemTrustStore")).isEqualTo("false");
		assertThat(driverPassed.get()).isEmpty(); // credentials are cleared after the probe
		var environment = context.getEnvironment();
		assertThat(environment.getProperty("spring.datasource.url")).isEqualTo(URL);
		assertThat(environment.getProperty("spring.datasource.hikari.jdbc-url")).isEqualTo(URL);
		assertThat(environment.getProperty("spring.flyway.default-schema")).isEqualTo(SCHEMA);
		assertThat(environment.getProperty("spring.flyway.create-schemas")).isEqualTo("false");
		assertThat(environment.getProperty("spring.datasource.hikari.data-source-properties.sslMode"))
				.isEqualTo("VERIFY_IDENTITY");
	}

	@ParameterizedTest
	@ValueSource(strings = {
			AZURE_URL,
			"jdbc:mysql://20.215.0.10:3306/" + SCHEMA + "?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql://10.0.0.5:3306/" + SCHEMA + "?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql://localhost:3399/" + SCHEMA + "?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql://127.0.0.1.example.test:3399/" + SCHEMA + "?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql://127.0.0.2:3399/" + SCHEMA + "?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql://[::1]:3399/" + SCHEMA + "?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql://127.0.0.1:3399,example-server.mysql.database.azure.com:3306/" + SCHEMA + "?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql://address=(host=example-server.mysql.database.azure.com)(port=3306)/" + SCHEMA + "?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql:loadbalance://127.0.0.1:3399/" + SCHEMA + "?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql://user:secret@127.0.0.1:3399/" + SCHEMA + "?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql://127.0.0.1/" + SCHEMA + "?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql://127.0.0.1:3399/pharmassist?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql://127.0.0.1:3399/pharmassist_staging?sslMode=VERIFY_IDENTITY",
			"jdbc:mysql://127.0.0.1:3399/" + SCHEMA + "?sslMode=REQUIRED",
			"jdbc:mysql://127.0.0.1:3399/" + SCHEMA + "?sslMode=VERIFY_IDENTITY&sslMode=DISABLED",
			"jdbc:mysql://127.0.0.1:3399/" + SCHEMA,
			"jdbc:mysql://127.0.0.1:99999/" + SCHEMA + "?sslMode=VERIFY_IDENTITY" })
	void cloudRemoteAliasAndMultiHostTargetsAreRejectedBeforeConnecting(String target) throws Exception {
		Map<String, Object> variables = variables(manifest(Map.of("jdbcUrl", target)));
		variables.put("PHARMASSIST_TEST_DB_URL", target);
		variables.put("DB_URL", target);
		assertRejectedBeforeConnection(variables, Map.of(), "LOCAL_URL");
	}

	@Test
	void plainDbUrlToTheCloudWithoutTheExplicitTestTargetIsRejected() throws Exception {
		Map<String, Object> variables = variables(manifest(Map.of()));
		variables.remove("PHARMASSIST_TEST_DB_URL");
		variables.put("DB_URL", AZURE_URL);
		assertRejectedBeforeConnection(variables, Map.of(), "REQUIRED_INPUT");
	}

	@Test
	void dbUrlThatDiffersFromTheVerifiedTestTargetIsRejected() throws Exception {
		Map<String, Object> variables = variables(manifest(Map.of()));
		variables.put("DB_URL", AZURE_URL);
		assertRejectedBeforeConnection(variables, Map.of(), "TARGET_OVERRIDE");
	}

	static Stream<Arguments> alternateDatasourceOverrides() {
		return Stream.of(
				Arguments.of("spring.datasource.url", AZURE_URL),
				Arguments.of("spring.datasource.hikari.jdbc-url", AZURE_URL),
				Arguments.of("spring.flyway.url", AZURE_URL),
				Arguments.of("spring.flyway.user", "pharmassist_migrator"),
				Arguments.of("spring.datasource.hikari.data-source-class-name", "com.mysql.cj.jdbc.MysqlDataSource"),
				Arguments.of("spring.datasource.jndi-name", "java:comp/env/jdbc/azure"),
				Arguments.of("spring.jpa.properties.jakarta.persistence.jdbc.url", AZURE_URL),
				Arguments.of("spring.datasource.hikari.data-source-properties.sslMode", "DISABLED"));
	}

	@ParameterizedTest
	@MethodSource("alternateDatasourceOverrides")
	void alternateDatasourcePropertiesCannotRedirectTheTestConnection(String property, String value) throws Exception {
		assertRejectedBeforeConnection(variables(manifest(Map.of())), Map.of(property, value), "STAGING_POLICY");
	}

	@Test
	void environmentVariableDatasourceOverrideCannotRedirectTheTestConnection() throws Exception {
		Map<String, Object> variables = variables(manifest(Map.of()));
		variables.put("SPRING_DATASOURCE_URL", AZURE_URL);
		assertRejectedBeforeConnection(variables, Map.of(), "STAGING_POLICY");
	}

	@ParameterizedTest
	@ValueSource(strings = { "spring.datasource.hikari.connection-init-sql", "spring.datasource.hikari.schema",
			"spring.flyway.init-sql", "spring.jpa.properties.hibernate.default_schema" })
	void schemaRedirectionAndInitializationHooksAreRejected(String property) throws Exception {
		assertRejectedBeforeConnection(variables(manifest(Map.of())), Map.of(property, "pharmassist"), "TARGET_OVERRIDE");
	}

	@Test
	void anotherCatalogOrFlywaySchemaIsRejected() throws Exception {
		assertRejectedBeforeConnection(variables(manifest(Map.of())),
				Map.of("spring.flyway.default-schema", "pharmassist"), "TARGET_OVERRIDE");
		assertRejectedBeforeConnection(variables(manifest(Map.of())),
				Map.of("spring.flyway.schemas", SCHEMA + ",pharmassist"), "TARGET_OVERRIDE");
	}

	static Stream<Arguments> manifestTampering() {
		return Stream.of(
				Arguments.of(Map.of("nonce", "ffffffffffffffffffffffffffffffff"), "FIXTURE_MANIFEST"),
				Arguments.of(Map.of("jdbcUrl", "jdbc:mysql://127.0.0.1:3398/" + SCHEMA + "?sslMode=VERIFY_IDENTITY"), "FIXTURE_MANIFEST"),
				Arguments.of(Map.of("serverUuid", UUID.randomUUID().toString()), "FIXTURE_MANIFEST"),
				Arguments.of(Map.of("authority", "azure"), "FIXTURE_MANIFEST"),
				Arguments.of(Map.of("format", "v0"), "FIXTURE_MANIFEST"),
				Arguments.of(Map.of("expiresAt", Instant.now().minusSeconds(60).toString()), "FIXTURE_EXPIRED"),
				Arguments.of(Map.of("expiresAt", Instant.now().plusSeconds(3 * 86400).toString()), "FIXTURE_EXPIRED"),
				Arguments.of(Map.of("createdAt", Instant.now().plusSeconds(3600).toString(),
						"expiresAt", Instant.now().plusSeconds(7200).toString()), "FIXTURE_EXPIRED"),
				Arguments.of(Map.of("truststoreSha256", "0".repeat(64)), "FIXTURE_TRUST"),
				Arguments.of(Map.of("caSha256", "0".repeat(64)), "FIXTURE_TRUST"),
				Arguments.of(Map.of("password", "should-not-be-here"), "FIXTURE_MANIFEST"));
	}

	@ParameterizedTest
	@MethodSource("manifestTampering")
	void tamperedExpiredOrForeignManifestsAreRejected(Map<String, String> change, String rule) throws Exception {
		assertRejectedBeforeConnection(variables(manifest(change)), Map.of(), rule);
	}

	@Test
	void missingOrRelativeManifestIsRejected() throws Exception {
		Map<String, Object> variables = variables(manifest(Map.of()));
		variables.remove("PHARMASSIST_TEST_DB_MANIFEST");
		assertRejectedBeforeConnection(variables, Map.of(), "REQUIRED_INPUT");
		variables.put("PHARMASSIST_TEST_DB_MANIFEST", "fixture.properties");
		assertRejectedBeforeConnection(variables, Map.of(), "FIXTURE_MANIFEST");
	}

	@Test
	void aTruststoreOtherThanTheFixtureCaIsRejected() throws Exception {
		Map<String, Object> variables = variables(manifest(Map.of("truststoreSha256",
				TestDatabaseIsolation.sha256(Files.readAllBytes(otherTruststore)))));
		variables.put("DB_TRUSTSTORE_URL", otherTruststore.toUri().toString());
		assertRejectedBeforeConnection(variables, Map.of(), "FIXTURE_TRUST");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "default", "local", "staging,local" })
	void anythingButExactlyTheStagingPolicyProfileIsRejected(String profile) throws Exception {
		Map<String, Object> variables = variables(manifest(Map.of()));
		variables.put("SPRING_PROFILES_ACTIVE", profile);
		assertRejectedBeforeConnection(variables, Map.of(), "PROFILE");
	}

	@Test
	void invalidFixtureIdentityFormatsAreRejected() throws Exception {
		Map<String, Object> variables = variables(manifest(Map.of()));
		variables.put("PHARMASSIST_TEST_DB_NONCE", "not-a-nonce");
		assertRejectedBeforeConnection(variables, Map.of(), "FIXTURE_IDENTITY");
	}

	@Test
	void serverProbeFailuresAreFailClosedWithoutExposingDetails() throws Exception {
		GenericApplicationContext context = context(variables(manifest(Map.of())), Map.of());
		TestDatabaseIsolation gate = new TestDatabaseIsolation((url, driver, schema, uuid) -> {
			connections.incrementAndGet();
			throw new java.sql.SQLException("Access denied for user using password " + DB_PASSWORD);
		});
		assertThatThrownBy(() -> gate.initialize(context))
				.hasMessageContaining("SERVER_IDENTITY")
				.hasMessageNotContaining(DB_PASSWORD)
				.hasNoCause();
		assertThat(connections).hasValue(1);
	}

	@Test
	void unannotatedContextsWithDatabaseBeansAreRejectedBeforeInstantiation() {
		for (Class<?> type : List.of(DriverManagerDataSource.class, Flyway.class)) {
			DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
			beanFactory.registerBeanDefinition("database", new RootBeanDefinition(type));
			assertThatThrownBy(() -> TestDatabaseIsolationContextCustomizerFactory.unguardedContextGuard()
					.postProcessBeanFactory(beanFactory))
					.hasMessage(TestDatabaseIsolationContextCustomizerFactory.UNGUARDED_DATABASE_MESSAGE);
			assertThat(beanFactory.getSingletonCount()).isZero();
		}
		DefaultListableBeanFactory webOnly = new DefaultListableBeanFactory();
		webOnly.registerBeanDefinition("plain", new RootBeanDefinition(Object.class));
		TestDatabaseIsolationContextCustomizerFactory.unguardedContextGuard().postProcessBeanFactory(webOnly);
	}

	@Test
	void realSpringTestContextWithoutTheGateCannotStartTheApplicationDatabase() throws Exception {
		assertThatThrownBy(() -> new TestContextManager(UnguardedSpringBootTest.class).getTestContext()
				.getApplicationContext())
				.rootCause().hasMessageContaining("UNGUARDED_CONTEXT");
	}

	@Test
	void realSpringTestContextPointedAtTheCloudIsRejectedBeforeAnyConnection() throws Exception {
		assertThatThrownBy(() -> new TestContextManager(CloudTargetedIsolatedTest.class).getTestContext()
				.getApplicationContext())
				.rootCause().hasMessageContaining("LOCAL_URL");
	}

	static Stream<Arguments> lateConnectionOverrides() {
		return Stream.of(
				Arguments.of("DB_URL", AZURE_URL),
				Arguments.of("spring.datasource.url", AZURE_URL),
				Arguments.of("spring.datasource.hikari.jdbc-url", AZURE_URL),
				Arguments.of("DB_USERNAME", "unexpected-admin"),
				Arguments.of("DB_PASSWORD", "synthetic-late-secret"),
				Arguments.of("spring.datasource.hikari.username", "unexpected-admin"),
				Arguments.of("spring.datasource.hikari.password", "synthetic-late-secret"),
				Arguments.of("spring.datasource.hikari.data-source-properties.sslMode", "DISABLED"),
				Arguments.of("spring.datasource.hikari.data-source-properties.tlsVersions", "TLSv1.1"),
				Arguments.of("spring.datasource.hikari.data-source-properties.fallbackToSystemTrustStore", "true"),
				Arguments.of("spring.datasource.hikari.data-source-properties.trustCertificateKeyStoreUrl", "file:/unverified.p12"),
				Arguments.of("spring.datasource.hikari.data-source-properties.trustCertificateKeyStorePassword", "synthetic-late-secret"),
				Arguments.of("spring.datasource.hikari.catalog", "pharmassist_staging"),
				Arguments.of("spring.datasource.hikari.schema", "pharmassist_staging"),
				Arguments.of("spring.flyway.url", AZURE_URL),
				Arguments.of("spring.flyway.default-schema", "pharmassist_staging"),
				Arguments.of("spring.flyway.schemas", SCHEMA + ",pharmassist_staging"),
				Arguments.of("spring.jpa.properties.hibernate.default_catalog", "pharmassist_staging"),
				Arguments.of("spring.jpa.properties.jakarta.persistence.jdbc.url", AZURE_URL));
	}

	@ParameterizedTest
	@MethodSource("lateConnectionOverrides")
	void dynamicRegistrarsCannotChangeVerifiedSettingsDuringActualRefresh(String property, String value) throws Exception {
		ConnectionAttempts attempts = new ConnectionAttempts();
		try (AnnotationConfigApplicationContext context = refreshContext(attempts,
				registry -> registry.add(property, () -> value))) {
			assertThat(connections).as("the original local identity probe").hasValue(1);
			assertThatThrownBy(context::refresh).hasStackTraceContaining("Unsafe test database [LATE_CONFIGURATION]")
					.hasStackTraceContaining(property)
					.hasMessageNotContaining(DB_PASSWORD).hasMessageNotContaining(TRUSTSTORE_PASSWORD)
					.hasMessageNotContaining("synthetic-late-secret");
			assertThat(attempts.total).as("no underlying datasource connection attempt").hasValue(0);
			assertThat(attempts.remote).as("no remote connection attempt").hasValue(0);
		}
	}

	@Test
	void aRegistrarCanRepeatTheVerifiedSettingsAndPublishOrdinaryApplicationProperties() throws Exception {
		ConnectionAttempts attempts = new ConnectionAttempts();
		try (AnnotationConfigApplicationContext context = refreshContext(attempts, registry -> {
			registry.add("spring.datasource.hikari.jdbc-url", () -> URL);
			registry.add("spring.datasource.hikari.username", () -> "pharmassist_test");
			registry.add("spring.datasource.hikari.password", () -> DB_PASSWORD);
			registry.add("spring.datasource.hikari.data-source-properties.sslMode", () -> "VERIFY_IDENTITY");
			registry.add("spring.datasource.hikari.catalog", () -> SCHEMA);
			registry.add("pharmassist.test.feature", () -> "enabled");
		})) {
			context.refresh();
			assertThat(context.getEnvironment().getProperty("pharmassist.test.feature")).isEqualTo("enabled");
			assertThat(attempts.total).hasValue(1);
			assertThat(attempts.remote).hasValue(0);
		}
	}

	@Test
	void lateRedirectionIsRejectedBeforeAnEagerDatasourceFactoryCanAttemptAConnection() throws Exception {
		ConnectionAttempts attempts = new ConnectionAttempts();
		try (AnnotationConfigApplicationContext context = refreshContext(attempts,
				registry -> registry.add("spring.datasource.hikari.jdbc-url", () -> AZURE_URL), EagerRefreshConfiguration.class)) {
			assertThatThrownBy(context::refresh).hasStackTraceContaining("Unsafe test database [LATE_CONFIGURATION]");
			assertThat(attempts.total).hasValue(0);
			assertThat(attempts.remote).hasValue(0);
		}
	}

	@Test
	void aDynamicSupplierChangingAfterRefreshIsRecheckedBeforeTheNextConnection() throws Exception {
		ConnectionAttempts attempts = new ConnectionAttempts();
		AtomicReference<String> target = new AtomicReference<>(URL);
		try (AnnotationConfigApplicationContext context = refreshContext(attempts,
				registry -> registry.add("spring.datasource.hikari.jdbc-url", target::get))) {
			context.refresh();
			target.set(AZURE_URL);
			assertThatThrownBy(() -> context.getBean(DataSource.class).getConnection())
					.hasMessageContaining("Unsafe test database [LATE_CONFIGURATION]");
			assertThat(attempts.total).as("only the first approved fake connection occurred").hasValue(1);
			assertThat(attempts.remote).hasValue(0);
		}
	}

	@Test
	void mutationOfTheBoundPoolIsRejectedEvenWhenTheEnvironmentStillMatches() throws Exception {
		ConnectionAttempts attempts = new ConnectionAttempts();
		try (AnnotationConfigApplicationContext context = refreshContext(attempts, registry -> { })) {
			context.refresh();
			attempts.target.get().setJdbcUrl(AZURE_URL);
			assertThatThrownBy(() -> context.getBean(DataSource.class).getConnection())
					.hasMessageContaining("Unsafe test database [LATE_CONFIGURATION]");
			assertThat(attempts.total).hasValue(1);
			assertThat(attempts.remote).hasValue(0);
		}
	}

	@Test
	void alternatePerCallCredentialsAndRawPoolUnwrappingCannotBypassTheConnectionGate() throws Exception {
		ConnectionAttempts attempts = new ConnectionAttempts();
		try (AnnotationConfigApplicationContext context = refreshContext(attempts, registry -> { })) {
			context.refresh();
			DataSource source = context.getBean(DataSource.class);
			assertThatThrownBy(() -> source.getConnection("unexpected-admin", "synthetic-late-secret"))
					.hasMessageContaining("Unsafe test database [LATE_CONFIGURATION]")
					.hasMessageNotContaining("synthetic-late-secret");
			assertThatThrownBy(() -> source.unwrap(HikariDataSource.class)).isInstanceOf(SQLException.class);
			assertThat(attempts.total).hasValue(1);
			assertThat(attempts.remote).hasValue(0);
		}
	}

	private AnnotationConfigApplicationContext refreshContext(ConnectionAttempts attempts, DynamicPropertyRegistrar registrar)
			throws Exception {
		return refreshContext(attempts, registrar, RefreshConfiguration.class);
	}

	private AnnotationConfigApplicationContext refreshContext(ConnectionAttempts attempts, DynamicPropertyRegistrar registrar,
			Class<?> configuration) throws Exception {
		AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
		context.setEnvironment(context(variables(manifest(Map.of())), Map.of()).getEnvironment());
		gate().initialize(context);
		context.register(configuration);
		context.registerBean(ConnectionAttempts.class, () -> attempts);
		context.registerBean("lateFixtureProperties", DynamicPropertyRegistrar.class, () -> registrar);
		// The same standard Spring initializer used by a Spring TestContext, not a simulated addFirst.
		context.registerBean(DynamicPropertyRegistrarBeanInitializer.class);
		return context;
	}

	@TestConfiguration(proxyBeanMethods = false)
	@EnableConfigurationProperties
	static class RefreshConfiguration {
		@Bean
		@ConfigurationProperties("spring.datasource.hikari")
		RecordingDataSource dataSource(ConnectionAttempts attempts) {
			RecordingDataSource source = new RecordingDataSource(attempts);
			attempts.target.set(source);
			return source;
		}

		@Bean
		InitializingBean connectionConsumer(DataSource dataSource) {
			return () -> {
				try (Connection ignored = dataSource.getConnection()) {
					// A normal bean consumer obtains a connection during real context refresh.
				}
			};
		}
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class EagerRefreshConfiguration {
		@Bean
		RecordingDataSource dataSource(ConnectionAttempts attempts, org.springframework.core.env.Environment environment) {
			RecordingDataSource source = new RecordingDataSource(attempts);
			source.setJdbcUrl(environment.getProperty("spring.datasource.hikari.jdbc-url"));
			source.getConnection(); // models an eagerly connecting pool constructor/factory
			return source;
		}
	}

	static class ConnectionAttempts {
		final AtomicInteger total = new AtomicInteger();
		final AtomicInteger remote = new AtomicInteger();
		final AtomicReference<RecordingDataSource> target = new AtomicReference<>();
	}

	static class RecordingDataSource extends HikariDataSource {
		private final ConnectionAttempts attempts;

		RecordingDataSource(ConnectionAttempts attempts) {
			this.attempts = attempts;
		}

		@Override
		public Connection getConnection() {
			attempts.total.incrementAndGet();
			if (!URL.equals(getJdbcUrl())) {
				attempts.remote.incrementAndGet();
			}
			return org.mockito.Mockito.mock(Connection.class);
		}
	}

	@SpringBootTest
	static class UnguardedSpringBootTest {
	}

	@IsolatedDatabaseTest
	@TestPropertySource(properties = { "PHARMASSIST_TEST_DB_URL=" + AZURE_URL, "DB_URL=" + AZURE_URL })
	static class CloudTargetedIsolatedTest {
	}

	private TestDatabaseIsolation gate() {
		return new TestDatabaseIsolation((url, driver, schema, uuid) -> {
			connections.incrementAndGet();
			assertThat(url).isEqualTo(URL);
			assertThat(schema).isEqualTo(SCHEMA);
			assertThat(uuid).isEqualTo(SERVER_UUID);
			driverSeen.set((Properties) driver.clone());
			driverPassed.set(driver);
		});
	}

	private void assertRejectedBeforeConnection(Map<String, Object> variables, Map<String, Object> overrides, String rule)
			throws Exception {
		GenericApplicationContext context = context(variables, overrides);
		assertThatThrownBy(() -> gate().initialize(context))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Unsafe test database [" + rule + "]")
				.hasMessageNotContaining(DB_PASSWORD)
				.hasMessageNotContaining(TRUSTSTORE_PASSWORD)
				.hasNoCause();
		assertThat(connections).as("no connection attempt before rejection").hasValue(0);
		assertThat(context.getEnvironment().getPropertySources().contains("verified-isolated-test-database")).isFalse();
	}

	private GenericApplicationContext context(Map<String, Object> variables, Map<String, Object> overrides) {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
		environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
		environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource("testEnvironment", variables));
		environment.getPropertySources().addFirst(new MapPropertySource("testOverrides", new HashMap<>(overrides)));
		Object profiles = variables.get("SPRING_PROFILES_ACTIVE");
		if (profiles != null && !profiles.toString().isBlank()) {
			environment.setActiveProfiles(profiles.toString().split(","));
		}
		GenericApplicationContext context = new GenericApplicationContext();
		context.setEnvironment(environment);
		return context;
	}

	private Map<String, Object> variables(Path manifest) {
		Map<String, Object> variables = new HashMap<>();
		variables.put("SPRING_PROFILES_ACTIVE", "staging");
		variables.put("PHARMASSIST_TEST_DB_URL", URL);
		variables.put("DB_URL", URL);
		variables.put("DB_USERNAME", "pharmassist_test");
		variables.put("DB_PASSWORD", DB_PASSWORD);
		variables.put("PHARMASSIST_CORS_ALLOWED_ORIGINS", "https://app.example.test");
		variables.put("DB_TRUSTSTORE_URL", truststore.toUri().toString());
		variables.put("DB_TRUSTSTORE_PASSWORD", TRUSTSTORE_PASSWORD);
		variables.put("DB_TRUSTSTORE_TYPE", "PKCS12");
		byte[] rateLimitKey = new byte[32];
		new SecureRandom().nextBytes(rateLimitKey);
		variables.put("PHARMASSIST_RATE_LIMIT_HMAC_KEY", Base64.getEncoder().encodeToString(rateLimitKey));

        byte[] tcknEncryptionKey = new byte[32];
        byte[] tcknLookupKey = new byte[32];

        SecureRandom random = new SecureRandom();
        random.nextBytes(tcknEncryptionKey);
        random.nextBytes(tcknLookupKey);

        variables.put("PHARMASSIST_TCKN_ENCRYPTION_KEY",
                Base64.getEncoder().encodeToString(tcknEncryptionKey));

        variables.put("PHARMASSIST_TCKN_LOOKUP_HMAC_KEY",
                Base64.getEncoder().encodeToString(tcknLookupKey));
		variables.put("PHARMASSIST_TEST_DB_NONCE", NONCE);
		variables.put("PHARMASSIST_TEST_DB_SERVER_UUID", SERVER_UUID);
		variables.put("PHARMASSIST_TEST_DB_MANIFEST", manifest.toString());
		return variables;
	}

	private Path manifest(Map<String, String> changes) throws Exception {
		Properties manifest = new Properties();
		manifest.setProperty("format", "pharmassist-disposable-mysql-v1");
		manifest.setProperty("authority", "generated-local-docker-fixture");
		manifest.setProperty("nonce", NONCE);
		manifest.setProperty("jdbcUrl", URL);
		manifest.setProperty("serverUuid", SERVER_UUID);
		manifest.setProperty("truststoreSha256", truststoreSha256);
		manifest.setProperty("caSha256", caSha256);
		manifest.setProperty("createdAt", Instant.now().minusSeconds(60).toString());
		manifest.setProperty("expiresAt", Instant.now().plusSeconds(3600).toString());
		changes.forEach(manifest::setProperty);
		Path file = Files.createTempFile(work, "fixture", ".properties");
		try (var writer = Files.newBufferedWriter(file)) {
			manifest.store(writer, null);
		}
		return file;
	}

	private static Path trustOnlyCa(String commonName, String name) throws Exception {
		Path caStore = keys.resolve(name + "-ca.p12");
		Path certificate = keys.resolve(name + "-ca.pem");
		Path trust = keys.resolve(name + "-trust.p12");
		keytool("-genkeypair", "-alias", "ca", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
				"-dname", "CN=" + commonName, "-ext", "bc:c", "-keystore", caStore.toString(),
				"-storetype", "PKCS12", "-storepass", TRUSTSTORE_PASSWORD);
		keytool("-exportcert", "-rfc", "-alias", "ca", "-file", certificate.toString(), "-keystore", caStore.toString(),
				"-storetype", "PKCS12", "-storepass", TRUSTSTORE_PASSWORD);
		keytool("-importcert", "-noprompt", "-alias", "ca", "-file", certificate.toString(), "-keystore", trust.toString(),
				"-storetype", "PKCS12", "-storepass", TRUSTSTORE_PASSWORD);
		return trust;
	}

	private static void keytool(String... arguments) throws Exception {
		String executable = Path.of(System.getProperty("java.home"), "bin",
				System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool").toString();
		List<String> command = new java.util.ArrayList<>(List.of(executable));
		command.addAll(List.of(arguments));
		Process process = new ProcessBuilder(command).redirectErrorStream(true)
				.redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
		if (!process.waitFor(60, TimeUnit.SECONDS) || process.exitValue() != 0) {
			throw new IllegalStateException("keytool failed for the synthetic test CA");
		}
	}
}
