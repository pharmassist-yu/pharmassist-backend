package com.pharmassist.migration;

import java.util.Arrays;
import java.sql.SQLException;
import java.util.StringJoiner;

import javax.sql.DataSource;

import com.pharmassist.backend.config.RuntimeSchemaReadiness;
import org.flywaydb.core.Flyway;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;

/** Explicit one-shot migration entry point; no application scanning, JPA or HTTP server. */
public final class MigrationApplication {

	private MigrationApplication() {
	}

	public static void main(String[] args) {
		if (args.length != 0) {
			throw new IllegalStateException("Invalid migration configuration [MIGRATION_ARGUMENTS]: "
					+ "Use the secured staging environment; application command-line arguments are not accepted");
		}
		try (ConfigurableApplicationContext context = new MigrationSpringApplication().run()) {
			DataSource dataSource = context.getBean(DataSource.class);
			// One reviewed classpath migration set, on the secured DB_* identity. No
			// separate spring.flyway credentials or ambient Flyway switches are used.
			Flyway.configure(MigrationApplication.class.getClassLoader())
					.dataSource(dataSource)
					.locations("classpath:db/migration")
					.table("flyway_schema_history")
					.cleanDisabled(true)
					.validateOnMigrate(true)
					.ignoreMigrationPatterns(new String[0])
					.load()
					.migrate();
			RuntimeSchemaReadiness.requireCurrentSchema(dataSource);
			System.out.println("Controlled migration completed [MIGRATION_COMPLETE]; schema is ready");
		}
		catch (Exception exception) {
			throw new IllegalStateException("Controlled migration failed [MIGRATION_FAILED]; "
					+ "inspect the secured deployment configuration and reviewed migration result ("
					+ failureTypes(exception) + ")");
		}
	}

	private static String failureTypes(Throwable failure) {
		StringJoiner types = new StringJoiner(" <- ");
		for (Throwable cause = failure; cause != null && types.length() < 400; cause = cause.getCause()) {
			String type = cause.getClass().getSimpleName();
			if (cause instanceof SQLException sql) {
				type += "[vendor=" + sql.getErrorCode() + "]";
			}
			types.add(type);
		}
		return types.toString();
	}

	static final class MigrationSpringApplication extends SpringApplication {
		MigrationSpringApplication() {
			super(MigrationConfiguration.class);
			setWebApplicationType(WebApplicationType.NONE);
			setAddCommandLineProperties(false);
			setRegisterShutdownHook(false);
			setKeepAlive(false);
			setBannerMode(Banner.Mode.OFF);
			addInitializers(context -> {
				if (!Arrays.equals(context.getEnvironment().getActiveProfiles(), new String[] { "staging" })) {
					throw new IllegalStateException("Invalid migration configuration [MIGRATION_PROFILE]: "
							+ "Exactly the staging profile is required for the one-shot migration process");
				}
			});
		}

		@Override
		protected void bindToSpringApplication(ConfigurableEnvironment environment) {
			// spring.main.* cannot turn a controlled migration job into a web server,
			// add application sources, enable lazy startup or keep the process alive.
		}

		@Override
		protected ConfigurableApplicationContext createApplicationContext() {
			return new MigrationContext();
		}
	}

	/** Trusted job identity: constructed by this launcher, never selected by a deployment property. */
	public static final class MigrationContext extends AnnotationConfigApplicationContext {
		private MigrationContext() {
		}
	}

	// Kept outside the backend package so normal runtime component scanning cannot
	// discover this job configuration. Only JDBC infrastructure is imported.
	@Configuration(proxyBeanMethods = false)
	@Import(DataSourceAutoConfiguration.class)
	static class MigrationConfiguration {
	}
}
