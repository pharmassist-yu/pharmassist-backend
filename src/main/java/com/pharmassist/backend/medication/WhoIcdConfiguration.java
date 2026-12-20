package com.pharmassist.backend.medication;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * FR-1.3 condition source. Without both credentials no bean exists and condition selection
 * keeps failing closed with 503 CATALOG_UNAVAILABLE; saved conditions stay readable.
 */
@Configuration(proxyBeanMethods = false)
class WhoIcdConfiguration {
	@Bean
	@ConditionalOnProperty({WhoIcdConditionCatalog.CLIENT_ID, WhoIcdConditionCatalog.CLIENT_SECRET})
	ConditionCatalog whoIcdConditionCatalog(Environment environment) {
		return WhoIcdConditionCatalog.create(environment.getProperty(WhoIcdConditionCatalog.CLIENT_ID),
				environment.getProperty(WhoIcdConditionCatalog.CLIENT_SECRET));
	}
}
