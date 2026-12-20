package com.pharmassist.backend.auth;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.context.ApplicationContext;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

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

	public static MockHttpSession patient(ApplicationContext context, long accountId) {
		return session(context, accountId, "PATIENT");
	}

	/** A signed-in session for any role, e.g. to check that non-patients are refused. */
	public static MockHttpSession session(ApplicationContext context, long accountId, String role) {
		MockHttpSession session = new MockHttpSession();
		session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
				new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated(Long.toString(accountId), null,
						List.of(new SimpleGrantedAuthority("ROLE_" + role)))));
		Mockito.when(context.getBean(AuthSessionRepository.class).find(session.getId())).thenReturn(Optional.of(
				new AuthSessionRepository.SessionAccount(accountId, role.toLowerCase(java.util.Locale.ROOT) + "@example.invalid",
						"Test", role, true, Instant.now())));
		return session;
	}

	@Bean
	AuthSessionRepository authSessionRepository() {
		return Mockito.mock(AuthSessionRepository.class);
	}

	@Bean
	TcknRepository tcknRepository() {
		return Mockito.mock(TcknRepository.class);
	}
}
