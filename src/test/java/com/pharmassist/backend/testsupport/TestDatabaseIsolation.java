package com.pharmassist.backend.testsupport;

import java.io.ByteArrayInputStream;
import java.io.Reader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

import javax.naming.ldap.LdapName;
import javax.sql.DataSource;

import com.pharmassist.backend.config.StagingConfigurationInitializer;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.config.InstantiationAwareBeanPostProcessor;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.datasource.AbstractDataSource;

/** Test-classpath-only gate; no application DataSource/Flyway/Hibernate bean exists when this runs. */
public final class TestDatabaseIsolation implements ApplicationContextInitializer<ConfigurableApplicationContext>, Ordered {

	private static final Pattern LOCAL_URL = Pattern.compile(
			"jdbc:mysql://127\\.0\\.0\\.1:([1-9][0-9]{0,4})/(pharmassist_test_[a-z0-9_]{8,40})\\?sslMode=VERIFY_IDENTITY");
	private static final Set<String> MANIFEST_KEYS = Set.of("format", "authority", "nonce", "jdbcUrl", "serverUuid",
			"truststoreSha256", "caSha256", "createdAt", "expiresAt");
	private final ConnectionVerifier verifier;

	public TestDatabaseIsolation() {
		this(TestDatabaseIsolation::verifyActualServer);
	}

	TestDatabaseIsolation(ConnectionVerifier verifier) {
		this.verifier = verifier;
	}

	@Override
	public int getOrder() {
		return Ordered.HIGHEST_PRECEDENCE;
	}

	@Override
	public void initialize(ConfigurableApplicationContext context) {
		try {
			validateAndVerify(context);
		}
		catch (IsolationFailure failure) {
			throw failure;
		}
		catch (Exception exception) {
			// Neither a JDBC exception nor a parser/binding cause may expose credentials.
			throw invalid("CONFIGURATION", "Cannot verify isolated test database (" + exception.getClass().getSimpleName() + ")");
		}
	}

	private void validateAndVerify(ConfigurableApplicationContext context) throws Exception {
		ConfigurableEnvironment environment = context.getEnvironment();
		String url = required(environment, "PHARMASSIST_TEST_DB_URL");
		var match = LOCAL_URL.matcher(url);
		if (!match.matches() || Integer.parseInt(match.group(1)) > 65535) {
			throw invalid("LOCAL_URL", "PHARMASSIST_TEST_DB_URL must name one literal loopback MySQL test schema with VERIFY_IDENTITY");
		}
		String schema = match.group(2);
		String nonce = required(environment, "PHARMASSIST_TEST_DB_NONCE");
		String serverUuid = required(environment, "PHARMASSIST_TEST_DB_SERVER_UUID");
		if (!nonce.matches("[0-9a-f]{32}") || !serverUuid.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
			throw invalid("FIXTURE_IDENTITY", "PHARMASSIST_TEST_DB_NONCE and PHARMASSIST_TEST_DB_SERVER_UUID must identify the disposable fixture");
		}
		if (!"staging".equals(environment.getProperty("spring.profiles.active"))
				|| !Arrays.equals(environment.getActiveProfiles(), new String[] { "staging" })) {
			throw invalid("PROFILE", "Isolated database tests require exactly SPRING_PROFILES_ACTIVE=staging");
		}
		if (!url.equals(required(environment, "DB_URL"))) {
			throw invalid("TARGET_OVERRIDE", "DB_URL must equal the explicit PHARMASSIST_TEST_DB_URL");
		}
		Properties manifest = readManifest(required(environment, "PHARMASSIST_TEST_DB_MANIFEST"));
		if (!"pharmassist-disposable-mysql-v1".equals(manifest.getProperty("format"))
				|| !"generated-local-docker-fixture".equals(manifest.getProperty("authority"))
				|| !nonce.equals(manifest.getProperty("nonce")) || !url.equals(manifest.getProperty("jdbcUrl"))
				|| !serverUuid.equalsIgnoreCase(manifest.getProperty("serverUuid"))) {
			throw invalid("FIXTURE_MANIFEST", "The local fixture manifest does not match the opted-in target and identity");
		}
		Instant created = Instant.parse(manifest.getProperty("createdAt"));
		Instant expires = Instant.parse(manifest.getProperty("expiresAt"));
		Instant now = Instant.now();
		if (created.isAfter(now.plusSeconds(300)) || !expires.isAfter(now) || !expires.isAfter(created)
				|| Duration.between(created, expires).compareTo(Duration.ofHours(24)) > 0) {
			throw invalid("FIXTURE_EXPIRED", "The disposable test fixture manifest must be current and valid for at most 24 hours");
		}
		String truststoreUrl = required(environment, "DB_TRUSTSTORE_URL");
		String truststorePassword = required(environment, "DB_TRUSTSTORE_PASSWORD");
		if (!"PKCS12".equals(environment.getProperty("DB_TRUSTSTORE_TYPE", "PKCS12"))) {
			throw invalid("FIXTURE_TRUST", "DB_TRUSTSTORE_TYPE must be PKCS12");
		}
		validateFixtureTrust(truststoreUrl, truststorePassword, nonce, manifest);
		rejectAlternateSchemas(environment, schema);
		try {
			// Reuse the full staging TLS/URL/datasource/Flyway/JPA policy, before any connection.
			new StagingConfigurationInitializer().initialize(context);
		}
		catch (IllegalStateException rejected) {
			throw invalid("STAGING_POLICY", "The test datasource must satisfy the unchanged staging security policy");
		}
		Properties driver = new Properties();
		driver.setProperty("user", required(environment, "DB_USERNAME"));
		driver.setProperty("password", required(environment, "DB_PASSWORD"));
		driver.setProperty("sslMode", "VERIFY_IDENTITY");
		driver.setProperty("tlsVersions", "TLSv1.2,TLSv1.3");
		driver.setProperty("fallbackToSystemTrustStore", "false");
		driver.setProperty("trustCertificateKeyStoreUrl", truststoreUrl);
		driver.setProperty("trustCertificateKeyStorePassword", truststorePassword);
		driver.setProperty("trustCertificateKeyStoreType", "PKCS12");
		driver.setProperty("connectTimeout", "3000");
		driver.setProperty("socketTimeout", "3000");
		try {
			// Only this verified local, synthetic-CA target may receive the read-only identity probe.
			verifier.verify(url, driver, schema, serverUuid);
		}
		catch (IsolationFailure failure) {
			throw failure;
		}
		catch (Exception exception) {
			throw invalid("SERVER_IDENTITY", "The isolated local server identity/TLS probe failed (" + exception.getClass().getSimpleName() + ")");
		}
		finally {
			driver.clear();
		}
		Map<String, Object> pinned = Map.of(
				"DB_URL", url, "spring.datasource.url", url, "spring.datasource.hikari.jdbc-url", url,
				"spring.datasource.hikari.catalog", schema, "spring.flyway.default-schema", schema,
				"spring.flyway.schemas", schema, "spring.flyway.create-schemas", "false",
				"spring.sql.init.mode", "never", "PHARMASSIST_TEST_MYSQL_SERVER_UUID", serverUuid);
		environment.getPropertySources().addFirst(new MapPropertySource("verified-isolated-test-database", pinned));
		// Configuration registrars may publish higher-priority properties during refresh.
		// Validate after binding, then again at every actual connection boundary.
		context.getBeanFactory().registerSingleton("verifiedTestDataSourceGuard", new FinalDataSourceGuard(environment));
	}

	private static final class FinalDataSourceGuard implements InstantiationAwareBeanPostProcessor, Ordered {

		private static final List<String> SETTINGS = List.of(
				"DB_URL", "DB_USERNAME", "DB_PASSWORD", "DB_TRUSTSTORE_URL", "DB_TRUSTSTORE_PASSWORD", "DB_TRUSTSTORE_TYPE",
				"spring.profiles.active", "spring.datasource.url", "spring.datasource.username", "spring.datasource.password",
				"spring.datasource.type", "spring.datasource.driver-class-name", "spring.datasource.jndi-name",
				"spring.datasource.hikari.jdbc-url", "spring.datasource.hikari.username", "spring.datasource.hikari.password",
				"spring.datasource.hikari.driver-class-name", "spring.datasource.hikari.data-source-class-name",
				"spring.datasource.hikari.data-source-jndi", "spring.datasource.hikari.data-source-j-n-d-i",
				"spring.datasource.hikari.data-source", "spring.datasource.hikari.catalog", "spring.datasource.hikari.schema",
				"spring.datasource.hikari.connection-init-sql", "spring.datasource.hikari.connection-test-query",
				"spring.flyway.url", "spring.flyway.user", "spring.flyway.password", "spring.flyway.driver-class-name",
				"spring.flyway.default-schema", "spring.flyway.schemas", "spring.flyway.create-schemas",
				"spring.flyway.clean-disabled", "spring.flyway.init-sql", "spring.flyway.locations", "spring.sql.init.mode");
		private static final List<String> PROPERTY_MAPS = List.of("spring.datasource.hikari.data-source-properties",
				"spring.flyway.jdbc-properties", "spring.jpa.properties");
		private final ConfigurableEnvironment environment;
		private final Map<String, String> settings;
		private final Map<String, Map<String, String>> propertyMaps;

		private FinalDataSourceGuard(ConfigurableEnvironment environment) {
			this.environment = environment;
			Map<String, String> captured = new HashMap<>();
			SETTINGS.forEach(key -> captured.put(key, setting(key)));
			settings = Collections.unmodifiableMap(captured); // null means an override must remain absent
			Map<String, Map<String, String>> maps = new HashMap<>();
			PROPERTY_MAPS.forEach(prefix -> maps.put(prefix, propertyMap(prefix)));
			propertyMaps = Map.copyOf(maps);
		}

		@Override
		public int getOrder() {
			// ConfigurationPropertiesBindingPostProcessor must bind the Hikari object first.
			return Ordered.LOWEST_PRECEDENCE;
		}

		@Override
		public Object postProcessBeforeInstantiation(Class<?> beanClass, String beanName) {
			// A factory method may eagerly create a pool before returning its bean.
			validateEnvironment();
			return null;
		}

		@Override
		public Object postProcessBeforeInitialization(Object bean, String beanName) {
			validateEnvironment();
			if (bean instanceof DataSource) {
				if (!(bean instanceof HikariDataSource hikari)) {
					throw invalid("LATE_CONFIGURATION", "Only the verified Hikari datasource is allowed in isolated database tests");
				}
				validateBoundDataSource(hikari);
			}
			return bean;
		}

		@Override
		public Object postProcessAfterInitialization(Object bean, String beanName) {
			if (bean instanceof HikariDataSource hikari) {
				validateBoundDataSource(hikari);
				return new ConnectionCheckedDataSource(hikari, this);
			}
			return bean;
		}

		private void validateEnvironment() {
			try {
				for (String key : SETTINGS) {
					if (!Objects.equals(settings.get(key), setting(key))) {
						throw invalid("LATE_CONFIGURATION", key + " changed after the disposable fixture was verified");
					}
				}
				for (String prefix : PROPERTY_MAPS) {
					Map<String, String> expected = propertyMaps.get(prefix);
					Map<String, String> actual = propertyMap(prefix);
					if (!expected.equals(actual)) {
						Set<String> keys = new LinkedHashSet<>(expected.keySet());
						keys.addAll(actual.keySet());
						String changed = keys.stream().filter(key -> !Objects.equals(expected.get(key), actual.get(key)))
								.findFirst().orElse("");
						String name = changed.matches("[A-Za-z0-9_.-]+") ? prefix + "." + changed : prefix;
						throw invalid("LATE_CONFIGURATION", name + " changed after the disposable fixture was verified");
					}
				}
			}
			catch (IsolationFailure failure) {
				throw failure;
			}
			catch (Exception failure) {
				throw invalid("LATE_CONFIGURATION", "Final test datasource settings could not be safely resolved");
			}
		}

		private void validateBoundDataSource(HikariDataSource hikari) {
			validateEnvironment();
			Map<String, String> actual = new HashMap<>();
			hikari.getDataSourceProperties().forEach((key, value) -> actual.put(key.toString(), value.toString()));
			if (!Objects.equals(hikari.getJdbcUrl(), settings.get("spring.datasource.hikari.jdbc-url"))
					|| !Objects.equals(hikari.getUsername(), settings.get("spring.datasource.hikari.username"))
					|| !Objects.equals(hikari.getPassword(), settings.get("spring.datasource.hikari.password"))
					|| !Objects.equals(hikari.getDriverClassName(), settings.get("spring.datasource.hikari.driver-class-name"))
					|| !Objects.equals(hikari.getCatalog(), settings.get("spring.datasource.hikari.catalog"))
					|| hikari.getSchema() != null || hikari.getConnectionInitSql() != null || hikari.getConnectionTestQuery() != null
					|| hikari.getDataSource() != null || hikari.getDataSourceClassName() != null || hikari.getDataSourceJNDI() != null
					|| !actual.equals(propertyMaps.get("spring.datasource.hikari.data-source-properties"))) {
				throw invalid("LATE_CONFIGURATION", "The bound Hikari URL, credentials, TLS properties or schema differ from the verified fixture");
			}
		}

		private String setting(String key) {
			return key.startsWith("spring.") ? Binder.get(environment).bind(key, String.class).orElse(null)
					: environment.getProperty(key);
		}

		private Map<String, String> propertyMap(String prefix) {
			return Map.copyOf(Binder.get(environment).bind(prefix, Bindable.mapOf(String.class, String.class)).orElse(Map.of()));
		}
	}

	/** The underlying pool is private and cannot be unwrapped to bypass the connection check. */
	private static final class ConnectionCheckedDataSource extends AbstractDataSource implements AutoCloseable {
		private final HikariDataSource target;
		private final FinalDataSourceGuard guard;

		private ConnectionCheckedDataSource(HikariDataSource target, FinalDataSourceGuard guard) {
			this.target = target;
			this.guard = guard;
		}

		@Override
		public Connection getConnection() throws SQLException {
			guard.validateBoundDataSource(target);
			return target.getConnection();
		}

		@Override
		public Connection getConnection(String username, String password) throws SQLException {
			guard.validateBoundDataSource(target);
			if (!Objects.equals(username, guard.settings.get("spring.datasource.hikari.username"))
					|| !Objects.equals(password, guard.settings.get("spring.datasource.hikari.password"))) {
				throw invalid("LATE_CONFIGURATION", "Per-call credentials must match the verified fixture account");
			}
			return target.getConnection();
		}

		@Override
		public void close() {
			target.close();
		}
	}

	private static Properties readManifest(String location) throws Exception {
		Path path = Path.of(location);
		if (!path.isAbsolute() || !Files.isRegularFile(path) || !Files.isReadable(path) || Files.size(path) > 16384) {
			throw invalid("FIXTURE_MANIFEST", "PHARMASSIST_TEST_DB_MANIFEST must identify a readable local fixture manifest");
		}
		Properties properties = new Properties();
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			properties.load(reader);
		}
		if (!properties.stringPropertyNames().equals(MANIFEST_KEYS)) {
			throw invalid("FIXTURE_MANIFEST", "The fixture manifest must contain exactly the documented nonsecret fields");
		}
		return properties;
	}

	private static void validateFixtureTrust(String location, String password, String nonce, Properties manifest) throws Exception {
		URI uri = URI.create(location);
		if (!"file".equals(uri.getScheme()) || uri.getAuthority() != null || uri.getQuery() != null || uri.getFragment() != null) {
			throw invalid("FIXTURE_TRUST", "DB_TRUSTSTORE_URL must be a local file URL for the synthetic fixture truststore");
		}
		Path path = Path.of(uri);
		if (!Files.isRegularFile(path) || !Files.isReadable(path) || Files.size(path) > 1048576) {
			throw invalid("FIXTURE_TRUST", "The synthetic fixture truststore must be readable and bounded in size");
		}
		byte[] bytes = Files.readAllBytes(path);
		if (!sha256(bytes).equals(manifest.getProperty("truststoreSha256"))) {
			throw invalid("FIXTURE_TRUST", "The truststore fingerprint does not match the disposable fixture manifest");
		}
		KeyStore keyStore = KeyStore.getInstance("PKCS12");
		char[] characters = password.toCharArray();
		try {
			keyStore.load(new ByteArrayInputStream(bytes), characters);
		}
		finally {
			Arrays.fill(characters, '\0');
		}
		if (keyStore.size() != 1) {
			throw invalid("FIXTURE_TRUST", "The test truststore must contain exactly one synthetic CA and no keys");
		}
		String alias = keyStore.aliases().nextElement();
		if (keyStore.isKeyEntry(alias) || !(keyStore.getCertificate(alias) instanceof X509Certificate certificate)
				|| certificate.getBasicConstraints() < 0 || !certificate.getSubjectX500Principal().equals(certificate.getIssuerX500Principal())
				|| !sha256(certificate.getEncoded()).equals(manifest.getProperty("caSha256"))) {
			throw invalid("FIXTURE_TRUST", "The pinned synthetic CA identity must match the fixture manifest");
		}
		certificate.checkValidity();
		certificate.verify(certificate.getPublicKey());
		boolean matchingCn = new LdapName(certificate.getSubjectX500Principal().getName()).getRdns().stream()
				.anyMatch(rdn -> "CN".equalsIgnoreCase(rdn.getType()) && ("PharmAssist isolated test " + nonce).equals(rdn.getValue()));
		if (!matchingCn) {
			throw invalid("FIXTURE_TRUST", "The synthetic CA must be bound to PHARMASSIST_TEST_DB_NONCE");
		}
	}

	private static void rejectAlternateSchemas(ConfigurableEnvironment environment, String schema) {
		for (String key : List.of("spring.datasource.hikari.connection-init-sql", "spring.datasource.hikari.connection-test-query",
				"spring.datasource.hikari.schema", "spring.flyway.init-sql")) {
			if (Binder.get(environment).bind(key, String.class).isBound()) {
				throw invalid("TARGET_OVERRIDE", key + " cannot redirect or initialize the isolated test connection");
			}
		}
		// JPA provider keys contain underscores; bind the whole map as Boot's JpaProperties does.
		Binder.get(environment).bind("spring.jpa.properties", Bindable.mapOf(String.class, String.class))
				.orElse(Map.of()).keySet().forEach(key -> {
					String name = key.replace("-", "").replace("_", "").replace(".", "").toLowerCase(java.util.Locale.ROOT);
					if (name.equals("hibernatedefaultschema") || name.equals("hibernatedefaultcatalog")) {
						throw invalid("TARGET_OVERRIDE", "spring.jpa.properties." + key + " cannot redirect the isolated test schema");
					}
				});
		for (String key : List.of("spring.datasource.hikari.catalog", "spring.flyway.default-schema")) {
			String value = Binder.get(environment).bind(key, String.class).orElse(null);
			if (value != null && !schema.equals(value)) {
				throw invalid("TARGET_OVERRIDE", key + " must match the verified test schema");
			}
		}
		List<String> schemas = Binder.get(environment).bind("spring.flyway.schemas", Bindable.listOf(String.class)).orElse(null);
		if (schemas != null && !schemas.equals(List.of(schema))) {
			throw invalid("TARGET_OVERRIDE", "spring.flyway.schemas must contain only the verified test schema");
		}
	}

	private static void verifyActualServer(String url, Properties driver, String schema, String serverUuid) throws Exception {
		try (Connection connection = DriverManager.getConnection(url, driver)) {
			connection.setReadOnly(true);
			try (Statement statement = connection.createStatement();
					var result = statement.executeQuery("SELECT @@server_uuid, DATABASE()")) {
				if (!result.next() || !serverUuid.equalsIgnoreCase(result.getString(1)) || !schema.equals(result.getString(2))) {
					throw invalid("SERVER_IDENTITY", "The connected server UUID/schema does not match the disposable fixture");
				}
			}
			try (Statement statement = connection.createStatement();
					var result = statement.executeQuery("SHOW SESSION STATUS WHERE Variable_name IN ('Ssl_version', 'Ssl_cipher')")) {
				Properties status = new Properties();
				while (result.next()) {
					status.setProperty(result.getString(1), result.getString(2));
				}
				if (!Set.of("TLSv1.2", "TLSv1.3").contains(status.getProperty("Ssl_version"))
						|| status.getProperty("Ssl_cipher", "").isBlank()) {
					throw invalid("SERVER_IDENTITY", "The disposable fixture must negotiate verified TLS 1.2 or newer");
				}
			}
		}
	}

	private static String required(ConfigurableEnvironment environment, String key) {
		String value = environment.getProperty(key);
		if (value == null || value.isBlank() || value.contains("${")) {
			throw invalid("REQUIRED_INPUT", key + " must explicitly identify an isolated local test fixture");
		}
		return value;
	}

	static String sha256(byte[] bytes) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
	}

	private static IsolationFailure invalid(String rule, String reason) {
		return new IsolationFailure("Unsafe test database [" + rule + "]: " + reason);
	}

	@FunctionalInterface
	interface ConnectionVerifier {
		void verify(String url, Properties driver, String schema, String serverUuid) throws Exception;
	}

	private static final class IsolationFailure extends IllegalStateException {
		private IsolationFailure(String message) {
			super(message);
		}
	}
}
