package com.pharmassist.backend.auth;

import org.mockito.Mockito;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * For {@code @WebMvcTest} slices: the production security chain, with the database-backed session lookup
 * mocked. Slices without it would get Spring Boot's default chain instead of the real rules.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(SecurityConfiguration.class)
public class AuthSecurityTestSupport {

	@Bean
	AuthSessionRepository authSessionRepository() {
		return Mockito.mock(AuthSessionRepository.class);
	}

	@Bean
	TcknRepository tcknRepository() {
		return Mockito.mock(TcknRepository.class);
	}
}
