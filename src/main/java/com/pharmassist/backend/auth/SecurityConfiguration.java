package com.pharmassist.backend.auth;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderNotFoundException;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.session.web.http.HttpSessionIdResolver;

/**
 * SCRUM-132 security foundation (docs/authentication.md AUTH-01 to AUTH-05): deny by default, session-backed
 * authentication, CSRF for every state-changing web request and JSON 401/403 responses.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
@EnableScheduling
class SecurityConfiguration {

	static final String[] ROLES = { "PATIENT", "HEALTHCARE_PERSONNEL", "ADMIN" };

	@Bean
	SecurityFilterChain authenticationSecurityFilterChain(HttpSecurity http, AuthSessionRepository sessions,
			Clock authenticationClock, CsrfTokenRepository csrfTokenRepository,
			SecurityContextRepository securityContextRepository,
			TcknRepository tcknRepository) throws Exception {
		http.cors(Customizer.withDefaults())
				.csrf(csrf -> csrf.csrfTokenRepository(csrfTokenRepository)
						.requireCsrfProtectionMatcher(AuthEndpoints::requiresCsrf))
				.securityContext(context -> context.securityContextRepository(securityContextRepository))
				.requestCache(cache -> cache.disable())
				.formLogin(form -> form.disable())
				.httpBasic(basic -> basic.disable())
				.logout(logout -> logout.disable())
				.exceptionHandling(errors -> errors
						.authenticationEntryPoint((request, response, failure) -> AuthError.UNAUTHENTICATED.write(response))
						.accessDeniedHandler((request, response, denied) -> (denied instanceof CsrfException
								? AuthError.CSRF_INVALID : AuthError.FORBIDDEN).write(response)))
				.addFilterBefore(new AuthSessionGuard(sessions, authenticationClock), CsrfFilter.class)
				.addFilterAfter(new PatientTcknGate(tcknRepository), CsrfFilter.class)
				.authorizeHttpRequests(requests -> requests
						.requestMatchers(AuthEndpoints.PUBLIC).permitAll()
						.requestMatchers(HttpMethod.GET, AuthEndpoints.ME).hasAnyRole(ROLES)
						.requestMatchers(HttpMethod.POST, AuthEndpoints.LOGOUT, AuthEndpoints.ACTIVITY).hasAnyRole(ROLES)
						.requestMatchers(HttpMethod.PUT, AuthEndpoints.TCKN).hasRole("PATIENT")
						.requestMatchers(AuthEndpoints.TCKN).denyAll()
						.requestMatchers(HttpMethod.GET, ProfileEndpoints.readPaths()).hasRole("PATIENT")
						.requestMatchers(HttpMethod.HEAD, ProfileEndpoints.readPaths()).hasRole("PATIENT")
						.requestMatchers(HttpMethod.POST, ProfileEndpoints.lists()).hasRole("PATIENT")
						.requestMatchers(HttpMethod.PUT, ProfileEndpoints.BASE + "/demographics").hasRole("PATIENT")
						.requestMatchers(HttpMethod.PUT, ProfileEndpoints.listPaths("/status")).hasRole("PATIENT")
						.requestMatchers(HttpMethod.PUT, ProfileEndpoints.listPaths("/{entryId}")).hasRole("PATIENT")
						.requestMatchers(HttpMethod.DELETE, ProfileEndpoints.listPaths("/{entryId}")).hasRole("PATIENT")
						// Let MVC return 405 only on known profile paths. The entry segment also matches /status.
						.requestMatchers(HttpMethod.PATCH, ProfileEndpoints.readPaths()).hasRole("PATIENT")
						.requestMatchers(HttpMethod.PATCH, ProfileEndpoints.listPaths("/{entryId}")).hasRole("PATIENT")
						// SCRUM-134: POST is the operation; other methods reach MVC only to answer 405. CSRF still
						// applies to every state-changing method.
						.requestMatchers(ProfileEndpoints.ACTIVE_ALLERGY_ASSESSMENT).hasRole("PATIENT")
						.anyRequest().denyAll());
		return http.build();
	}

	/**
	 * Session-stored CSRF token, read from the {@code X-CSRF-TOKEN} header; BREACH-masked by default. Saving a
	 * token never creates a session.
	 */
	@Bean
	CsrfTokenRepository csrfTokenRepository() {
		return new SessionBoundCsrfTokenRepository();
	}

	@Bean
	SecurityContextRepository securityContextRepository() {
		return new HttpSessionSecurityContextRepository();
	}

	/** AUTH-02: Argon2id, 16-byte salt, 32-byte hash, parallelism 1, 19,456 KiB memory, 2 iterations. */
	@Bean
	PasswordEncoder passwordEncoder() {
		return new Argon2PasswordEncoder(16, 32, 1, 19_456, 2);
	}

	/**
	 * Credentials are verified only by {@code POST /api/v1/auth/login}. This bean also stops Spring Boot from
	 * creating its default in-memory user and logging a generated password.
	 */
	@Bean
	AuthenticationManager authenticationManager() {
		return authentication -> {
			throw new ProviderNotFoundException("No framework authentication mechanism is enabled");
		};
	}

	@Bean
	Clock authenticationClock() {
		return Clock.systemUTC();
	}

	/** Picked up by Spring Session's {@code SessionRepositoryFilter} in place of the default cookie resolver. */
	@Bean
	HttpSessionIdResolver httpSessionIdResolver() {
		return new AuthTransportSessionIdResolver();
	}
}
