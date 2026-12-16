package com.pharmassist.backend.config;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.UnrecoverableKeyException;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.pharmassist.backend.auth.RateLimitKeyPolicy;
import com.pharmassist.backend.auth.TcknKeyPolicy;
import com.pharmassist.migration.MigrationApplication;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/** Validates deployment profiles and staging policy before any bean can open a connection. */
public class StagingConfigurationInitializer
		implements ApplicationContextInitializer<ConfigurableApplicationContext> {

	private static final String TLS_VERSIONS = "TLSv1.2,TLSv1.3";
	private static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";
	static final String RATE_LIMIT_KEY = RateLimitKeyPolicy.VARIABLE;
	private static final String HIKARI_TYPE = "com.zaxxer.hikari.HikariDataSource";
	private static final Set<String> CONNECTION_PROPERTIES = Set.of("usessl", "requiressl",
			"verifyservercertificate", "enabledtlsprotocols", "enabledsslciphersuites",
			"fallbacktosystemtruststore", "useconfigs", "user", "username", "password",
			"password1", "password2", "password3", "trustmanagerfactoryprovider",
			"keymanagerfactoryprovider", "keystoreprovider", "fipscompliantjsse",
			"host", "port", "dbname", "database", "databasename", "servername", "address",
			"protocol", "url", "jdbcurl");
	private final boolean cloudRuntime;

	public StagingConfigurationInitializer() {
		// Only the cloud target contains this root-owned marker. Environment and JVM
		// properties cannot disable it; /app is not writable by the application user.
		this(Files.exists(Path.of("/app/.cloud-runtime")));
	}

	StagingConfigurationInitializer(boolean cloudRuntime) {
		this.cloudRuntime = cloudRuntime;
	}

	@Override
	public void initialize(ConfigurableApplicationContext context) {
		ConfigurableEnvironment environment = context.getEnvironment();
		String phase = "profile selection";
		try {
			if (requiresStaging(environment)) {
				phase = "staging datasource validation";
				validateAndSecure(context, environment);
			}
		}
		catch (ConfigurationFailure exception) {
			throw exception;
		}
		catch (Exception exception) {
			// Raw messages and cause chains may contain secrets; expose only the type.
			throw invalid("CONFIGURATION_ERROR", "Cannot validate " + phase + " ("
					+ exception.getClass().getSimpleName() + ")");
		}
	}

	private boolean requiresStaging(ConfigurableEnvironment environment) {
		String configured = environment.getProperty("spring.profiles.active");
		String[] active = environment.getActiveProfiles();
		String[] effective = active.length == 0 ? environment.getDefaultProfiles() : active;
		if ((configured != null && configured.isBlank()) || effective.length != 1
				|| !Set.of("default", "local", "staging").contains(effective[0])
				|| (cloudRuntime && (active.length != 1 || !"staging".equals(active[0]) || configured == null))) {
			throw invalid("PROFILE_POLICY", "Cloud image requires exactly explicit SPRING_PROFILES_ACTIVE=staging; "
					+ "development supports default/local or secured staging; blank and unsupported profiles are rejected");
		}
		return "staging".equals(effective[0]);
	}

	private void validateAndSecure(ConfigurableApplicationContext context, ConfigurableEnvironment environment) {
		for (var source : environment.getPropertySources()) {
			if (source.getName().toLowerCase(Locale.ROOT).contains(".env")) {
				throw invalid("DOTENV_IMPORT", "Staging cannot import a local .env file");
			}
		}
		String url = required(environment, "DB_URL");
		String username = required(environment, "DB_USERNAME");
		String password = required(environment, "DB_PASSWORD");
		String origins = required(environment, "PHARMASSIST_CORS_ALLOWED_ORIGINS");
		validateUrl(url);
		if (!username.matches("[A-Za-z0-9_.@-]{1,32}")) {
			throw invalid("DB_USERNAME", "DB_USERNAME must contain 1-32 MySQL account-name characters");
		}
		validateOrigins(origins);
		// Migration jobs do not need runtime cryptographic secrets.
		if (context.getClass() != MigrationApplication.MigrationContext.class) {
			String rateLimitKey = required(environment, RATE_LIMIT_KEY);
			validateRateLimitKey(rateLimitKey);
			try {
				TcknKeyPolicy.validate(
						required(environment, TcknKeyPolicy.ENCRYPTION_VARIABLE),
						required(environment, TcknKeyPolicy.LOOKUP_VARIABLE),
						rateLimitKey);
			}
			catch (TcknKeyPolicy.InvalidKey rejected) {
				throw invalid("TCKN_KEY", rejected.getMessage());
			}
		}

		String truststoreUrl = required(environment, "DB_TRUSTSTORE_URL");
		String truststorePassword = required(environment, "DB_TRUSTSTORE_PASSWORD");
		String truststoreType = environment.getProperty("DB_TRUSTSTORE_TYPE", "PKCS12");
		validateTruststore(truststoreUrl, truststorePassword, truststoreType);

		Map<String, String> secured = new HashMap<>(Map.of(
				"spring.datasource.url", url, "spring.datasource.username", username,
				"spring.datasource.password", password, "spring.datasource.type", HIKARI_TYPE,
				"spring.datasource.driver-class-name", MYSQL_DRIVER,
				"spring.datasource.hikari.jdbc-url", url, "spring.datasource.hikari.username", username,
				"spring.datasource.hikari.password", password, "spring.datasource.hikari.driver-class-name", MYSQL_DRIVER,
				"pharmassist.cors.allowed-origins", origins));
		secured.forEach((key, value) -> requireMatching(environment, key, value, "DATASOURCE_OVERRIDE"));
		for (String key : List.of("spring.datasource.jndi-name", "spring.datasource.hikari.data-source-class-name",
				"spring.datasource.hikari.data-source-jndi", "spring.datasource.hikari.data-source-j-n-d-i",
				"spring.datasource.hikari.data-source")) {
			rejectPresent(environment, key, "DATASOURCE_OVERRIDE");
		}
		if (System.getProperty("hikaricp.configurationFile") != null || environment.containsProperty("hikaricp.configurationFile")) {
			throw invalid("HIKARI_EXTERNAL_CONFIGURATION", "hikaricp.configurationFile cannot replace the secured datasource");
		}
		for (String key : Set.of("spring.flyway.url", "spring.flyway.user", "spring.flyway.password",
				"spring.flyway.driver-class-name")) {
			rejectPresent(environment, key, "FLYWAY_CONNECTION_OVERRIDE");
		}
		if (!properties(environment, "spring.flyway.jdbc-properties").isEmpty()) {
			throw invalid("FLYWAY_CONNECTION_OVERRIDE", "spring.flyway.jdbc-properties cannot replace the shared secured datasource");
		}
		// Ordinary JPA tuning remains available; only alternate connection paths are blocked.
		properties(environment, "spring.jpa.properties").forEach((key, value) -> {
			String name = normalize(key);
			if (Set.of("hibernateconnection", "hibernatehikari", "hibernatec3p0", "hibernateagroal", "hibernateproxool",
					"hibernatemultitenantconnectionprovider", "jakartapersistencejdbc", "javaxpersistencejdbc",
					"jakartapersistencejtadatasource", "javaxpersistencejtadatasource",
					"jakartapersistencenonjtadatasource", "javaxpersistencenonjtadatasource",
					"jakartapersistenceprovider", "javaxpersistenceprovider").stream().anyMatch(name::startsWith)) {
				throw invalid("JPA_CONNECTION_OVERRIDE", "spring.jpa.properties." + key + " cannot replace the shared secured datasource");
			}
		});
		requireMatching(environment, "spring.flyway.clean-disabled", "true", "FLYWAY_CLEAN");
		secured.put("spring.flyway.clean-disabled", "true");

		// One transport policy, used for both validation and canonical driver binding.
		Map<String, String> driverProperties = Map.of(
				"sslMode", "VERIFY_IDENTITY", "tlsVersions", TLS_VERSIONS,
				"fallbackToSystemTrustStore", "false", "trustCertificateKeyStoreUrl", truststoreUrl,
				"trustCertificateKeyStorePassword", truststorePassword, "trustCertificateKeyStoreType", truststoreType);
		Map<String, String> normalized = new HashMap<>();
		driverProperties.forEach((key, value) -> {
			normalized.put(normalize(key), value);
			// Also catch common underscore-separated OS spellings which Spring's map
			// Binder does not enumerate when no matching ConfigData key exists.
			String property = "spring.datasource.hikari.data-source-properties." + key;
			String configured = environment.getProperty(property);
			if (configured != null && !configured.equals(value)) {
				throw invalid("DATASOURCE_TLS_PROPERTY", property + " conflicts with the TLS policy");
			}
		});
		properties(environment, "spring.datasource.hikari.data-source-properties").forEach((key, value) -> {
			String expected = normalized.get(normalize(key));
			if (expected != null ? !expected.equals(value) : isConnectionProperty(key)) {
				throw invalid("DATASOURCE_TLS_PROPERTY",
						"spring.datasource.hikari.data-source-properties." + key + " conflicts with the TLS policy");
			}
		});
		driverProperties.forEach((key, value) -> secured.put("spring.datasource.hikari.data-source-properties." + key, value));
		validateCloudExecutionIdentity(context, environment, username, secured);
		secured.put("logging.level.com.zaxxer.hikari.HikariConfig", "INFO");
		environment.getPropertySources().addFirst(new MapPropertySource("secured-staging-datasource", new HashMap<>(secured)));
		// Logging is initialized before context initializers; enforce its effective level too.
		LoggingSystem.get(context.getClassLoader()).setLogLevel("com.zaxxer.hikari.HikariConfig", LogLevel.INFO);
	}

	private void validateCloudExecutionIdentity(ConfigurableApplicationContext context,
			ConfigurableEnvironment environment, String username, Map<String, String> secured) {
		if (!cloudRuntime) {
			return;
		}
		// Only the dedicated launcher constructs this final context type. Neither
		// spring.main.web-application-type=none nor an environment flag grants migration mode.
		if (context.getClass() == MigrationApplication.MigrationContext.class) {
			if (!"pharmassist_migrator".equals(username)) {
				throw invalid("CLOUD_MIGRATOR_ACCOUNT", "The controlled cloud migration process requires DB_USERNAME=pharmassist_migrator");
			}
			return;
		}
		if (!"pharmassist_app".equals(username)) {
			throw invalid("CLOUD_RUNTIME_ACCOUNT", "Normal cloud backend runtime requires DB_USERNAME=pharmassist_app; admin and migrator accounts are not permitted");
		}
		Boolean flywayEnabled;
		try {
			flywayEnabled = Binder.get(environment).bind("spring.flyway.enabled", Boolean.class).orElse(null);
		}
		catch (RuntimeException exception) {
			throw invalid("CLOUD_RUNTIME_FLYWAY", "Normal cloud backend runtime requires SPRING_FLYWAY_ENABLED=false");
		}
		if (!Boolean.FALSE.equals(flywayEnabled)) {
			throw invalid("CLOUD_RUNTIME_FLYWAY", "Normal cloud backend runtime requires SPRING_FLYWAY_ENABLED=false");
		}
		// Pin the checked effective value: the normal backend may only inspect history.
		secured.put("spring.flyway.enabled", "false");
	}

	private static String required(ConfigurableEnvironment environment, String key) {
		String value = environment.getProperty(key);
		if (value == null || value.isBlank() || value.contains("${")) {
			throw invalid("REQUIRED_VARIABLE", key + " is required and must not be blank");
		}
		return value;
	}

	private static void validateUrl(String url) {
		URI uri;
		try {
			if (!url.startsWith("jdbc:mysql://") || url.contains("%") || url.contains("\\")) {
				throw new IllegalArgumentException();
			}
			uri = URI.create(url.substring("jdbc:".length()));
			if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getFragment() != null
					|| uri.getPort() == 0 || uri.getPort() > 65535 || uri.getPath() == null
					|| !uri.getPath().matches("/[A-Za-z0-9_$-]+")) {
				throw new IllegalArgumentException();
			}
		}
		catch (IllegalArgumentException exception) {
			throw invalid("DB_URL_FORMAT", "DB_URL must be a single-host MySQL JDBC URL without credentials or encoded properties");
		}
		Map<String, String> query = new HashMap<>();
		if (uri.getRawQuery() != null) {
			for (String entry : uri.getRawQuery().split("&", -1)) {
				String[] pair = entry.split("=", 2);
				if (pair.length != 2 || !pair[0].matches("[A-Za-z][A-Za-z0-9]*") || pair[1].isBlank()
						|| query.putIfAbsent(normalize(pair[0]), pair[1]) != null
						|| (isConnectionProperty(pair[0]) && !Set.of("sslMode", "tlsVersions").contains(pair[0]))) {
					throw invalid("DB_URL_PARAMETER", "DB_URL contains an unsafe, duplicate or empty JDBC parameter");
				}
				try {
					if (pair[0].equals("characterEncoding") && !Charset.isSupported(pair[1])) {
						throw new IllegalArgumentException();
					}
					if (pair[0].equals("connectionTimeZone") && !Set.of("SERVER", "LOCAL").contains(pair[1])) {
						ZoneId.of(pair[1]);
					}
				}
				catch (IllegalArgumentException | java.time.DateTimeException exception) {
					throw invalid("DB_URL_PARAMETER", "DB_URL characterEncoding or connectionTimeZone is invalid");
				}
			}
		}
		if (!"VERIFY_IDENTITY".equals(query.get("sslmode"))) {
			throw invalid("DB_URL_TLS", "DB_URL must explicitly set sslMode=VERIFY_IDENTITY");
		}
		if (query.containsKey("tlsversions") && Arrays.stream(query.get("tlsversions").split(",", -1))
				.anyMatch(protocol -> !Set.of("TLSv1.2", "TLSv1.3").contains(protocol))) {
			throw invalid("DB_URL_TLS", "DB_URL tlsVersions must contain only TLSv1.2 and/or TLSv1.3");
		}
	}

	private static boolean isConnectionProperty(String key) {
		String name = normalize(key);
		return CONNECTION_PROPERTIES.contains(name) || name.startsWith("ssl") || name.startsWith("tls")
				|| name.startsWith("trustcertificate") || name.startsWith("clientcertificate")
				|| name.startsWith("socketfactory") || name.startsWith("propertiestransform");
	}

	/**
	 * SCRUM-132: the HMAC-SHA256 key for rate-limit subject hashes, checked with the same
	 * {@link RateLimitKeyPolicy} the application applies in every profile, but before any bean exists. The
	 * value, its decoded bytes and decoder messages never reach an exception or a log.
	 */
	private static void validateRateLimitKey(String encoded) {
		byte[] key;
		try {
			key = RateLimitKeyPolicy.decode(encoded);
		}
		catch (RateLimitKeyPolicy.InvalidKey rejected) {
			throw invalid("RATE_LIMIT_KEY", rejected.getMessage());
		}
		Arrays.fill(key, (byte) 0);
	}

	private static void validateOrigins(String origins) {
		try {
			for (String origin : origins.split(",", -1)) {
				URI uri = URI.create(origin.trim());
				if (origin.contains("*") || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
						|| uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
						|| uri.getFragment() != null || !uri.getPath().isEmpty()
						|| uri.getPort() == 0 || uri.getPort() > 65535) {
					throw invalid("CORS_ORIGINS", "PHARMASSIST_CORS_ALLOWED_ORIGINS must contain exact HTTP(S) origins without wildcards");
				}
			}
		}
		catch (IllegalArgumentException exception) {
			throw invalid("CORS_ORIGINS", "PHARMASSIST_CORS_ALLOWED_ORIGINS must contain valid HTTP(S) origins");
		}
	}

	private static void validateTruststore(String location, String password, String type) {
		if (!"PKCS12".equals(type)) {
			throw invalid("TRUSTSTORE_TYPE", "DB_TRUSTSTORE_TYPE must be PKCS12");
		}
		Path path;
		try {
			URI uri = URI.create(location);
			if (!"file".equals(uri.getScheme()) || uri.getAuthority() != null || uri.getQuery() != null || uri.getFragment() != null) {
				throw new IllegalArgumentException();
			}
			path = Path.of(uri);
		}
		catch (IllegalArgumentException exception) {
			throw invalid("TRUSTSTORE_LOCATION", "DB_TRUSTSTORE_URL must be an absolute local file: URL");
		}
		if (Files.notExists(path)) {
			throw invalid("TRUSTSTORE_MISSING", "DB_TRUSTSTORE_URL file does not exist");
		}
		if (!Files.isReadable(path)) {
			throw invalid("TRUSTSTORE_UNREADABLE", "DB_TRUSTSTORE_URL file is not readable by the application user");
		}
		if (!Files.isRegularFile(path)) {
			throw invalid("TRUSTSTORE_LOCATION", "DB_TRUSTSTORE_URL must identify a regular file");
		}
		char[] characters = password.toCharArray();
		try (InputStream stream = Files.newInputStream(path)) {
			KeyStore.getInstance(type).load(stream, characters);
		}
		catch (NoSuchFileException exception) {
			throw invalid("TRUSTSTORE_MISSING", "DB_TRUSTSTORE_URL file disappeared before loading");
		}
		catch (AccessDeniedException exception) {
			throw invalid("TRUSTSTORE_UNREADABLE", "DB_TRUSTSTORE_URL file cannot be opened by the application user");
		}
		catch (IOException exception) {
			throw invalid(exception.getCause() instanceof UnrecoverableKeyException ? "TRUSTSTORE_PASSWORD" : "TRUSTSTORE_FORMAT",
					"DB_TRUSTSTORE_URL could not be loaded; check DB_TRUSTSTORE_PASSWORD and PKCS12 file integrity/format (IOException)");
		}
		catch (Exception exception) {
			throw invalid("TRUSTSTORE_LOAD", "DB_TRUSTSTORE_URL could not be loaded (" + exception.getClass().getSimpleName() + ")");
		}
		finally {
			Arrays.fill(characters, '\0');
		}
	}

	private static Map<String, String> properties(ConfigurableEnvironment environment, String prefix) {
		return Binder.get(environment).bind(prefix, Bindable.mapOf(String.class, String.class)).orElseGet(Map::of);
	}

	private static void requireMatching(ConfigurableEnvironment environment, String key, String expected, String rule) {
		String actual = Binder.get(environment).bind(key, String.class).orElse(null);
		if (actual != null && !actual.equals(expected)) {
			throw invalid(rule, key + " conflicts with the secured datasource policy");
		}
	}

	private static void rejectPresent(ConfigurableEnvironment environment, String key, String rule) {
		if (environment.containsProperty(key) || Binder.get(environment).bind(key, String.class).isBound()) {
			throw invalid(rule, key + " cannot replace the shared secured datasource");
		}
	}

	private static String normalize(String key) {
		return key.replace("-", "").replace("_", "").replace(".", "").toLowerCase(java.util.Locale.ROOT);
	}

	private static ConfigurationFailure invalid(String rule, String reason) {
		return new ConfigurationFailure("Invalid deployment configuration [" + rule + "]: " + reason);
	}

	private static final class ConfigurationFailure extends IllegalStateException {
		private ConfigurationFailure(String message) {
			super(message);
		}
	}
}
