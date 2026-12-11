package com.pharmassist.backend.config;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import javax.sql.DataSource;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.server.WebServerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "spring.flyway.enabled", havingValue = "false")
class RuntimeSchemaReadinessConfiguration {

	private static final String READINESS_BEAN = "runtimeSchemaReadiness";

	@Bean
	@Lazy(false)
	RuntimeSchemaReadiness runtimeSchemaReadiness(DataSource dataSource) {
		return new RuntimeSchemaReadiness(dataSource);
	}

	@Bean
	static BeanFactoryPostProcessor schemaReadinessBeforeDatabaseAndHttpConsumers() {
		return beanFactory -> {
			Set<String> consumers = new LinkedHashSet<>(Arrays.asList(
					beanFactory.getBeanNamesForType(WebServerFactory.class, true, false)));
			// Boot's JPA factory must not fail first with an opaque missing-table error.
			if (beanFactory.containsBeanDefinition("entityManagerFactory")) {
				consumers.add("entityManagerFactory");
			}
			for (String consumer : consumers) {
				var definition = beanFactory.getBeanDefinition(consumer);
				Set<String> dependencies = new LinkedHashSet<>();
				if (definition.getDependsOn() != null) {
					dependencies.addAll(Arrays.asList(definition.getDependsOn()));
				}
				dependencies.add(READINESS_BEAN);
				definition.setDependsOn(dependencies.toArray(String[]::new));
			}
		};
	}
}
