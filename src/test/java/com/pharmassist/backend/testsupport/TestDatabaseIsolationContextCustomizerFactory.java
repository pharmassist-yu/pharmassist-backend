package com.pharmassist.backend.testsupport;

import java.util.List;

import javax.sql.DataSource;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.MergedContextConfiguration;

/**
 * Registered only on the test classpath; production startup never loads this factory.
 *
 * <p>Fail-closed for every Spring test context: {@link IsolatedDatabaseTest} contexts must pass the
 * isolated fixture verification before refresh, and any other test context is rejected before bean
 * instantiation if it would create a DataSource, Flyway or JPA EntityManagerFactory.
 */
public final class TestDatabaseIsolationContextCustomizerFactory implements ContextCustomizerFactory {

	static final String UNGUARDED_DATABASE_MESSAGE = "Unsafe test database [UNGUARDED_CONTEXT]: "
			+ "a test context that creates a DataSource, Flyway or JPA bean must use @IsolatedDatabaseTest";

	private static final List<String> DATABASE_BEAN_TYPES = List.of(
			"org.flywaydb.core.Flyway", "jakarta.persistence.EntityManagerFactory");

	@Override
	public ContextCustomizer createContextCustomizer(
			Class<?> testClass, List<ContextConfigurationAttributes> configAttributes) {
		return AnnotatedElementUtils.hasAnnotation(testClass, IsolatedDatabaseTest.class)
				? new IsolationCustomizer() : new NoDatabaseCustomizer();
	}

	private record IsolationCustomizer() implements ContextCustomizer {
		@Override
		public void customizeContext(ConfigurableApplicationContext context, MergedContextConfiguration mergedConfig) {
			new TestDatabaseIsolation().initialize(context);
		}
	}

	private record NoDatabaseCustomizer() implements ContextCustomizer {
		@Override
		public void customizeContext(ConfigurableApplicationContext context, MergedContextConfiguration mergedConfig) {
			context.addBeanFactoryPostProcessor(NoDatabaseCustomizer::rejectDatabaseBeans);
		}

		static void rejectDatabaseBeans(ConfigurableListableBeanFactory beanFactory) {
			// Bean definitions only; nothing is instantiated, so no connection can be opened first.
			boolean database = beanFactory.getBeanNamesForType(DataSource.class, true, false).length > 0;
			for (String type : DATABASE_BEAN_TYPES) {
				try {
					Class<?> beanType = Class.forName(type, false, beanFactory.getBeanClassLoader());
					database |= beanFactory.getBeanNamesForType(beanType, true, false).length > 0;
				}
				catch (ClassNotFoundException absent) {
					// The library is not on the test classpath, so it cannot create a connection.
				}
			}
			if (database) {
				throw new IllegalStateException(UNGUARDED_DATABASE_MESSAGE);
			}
		}
	}

	/** Exposed for the gate's own unit tests. */
	static BeanFactoryPostProcessor unguardedContextGuard() {
		return NoDatabaseCustomizer::rejectDatabaseBeans;
	}
}
