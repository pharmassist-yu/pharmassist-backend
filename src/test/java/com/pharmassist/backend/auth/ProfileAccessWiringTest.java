package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import org.apache.catalina.Context;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

import com.pharmassist.backend.auth.AuthSessionRepository.SessionAccount;

/**
 * SCRUM-133 pre-migration check: the application's own component scan, auto-configuration and embedded Tomcat,
 * with only the database layer removed (no DataSource, Flyway, JPA or Spring Session JDBC; JDBC access mocked).
 * Proves the filter order Tomcat actually executes and the TCKN bean the scan actually wires.
 *
 * <p>Not covered here: Spring Session's {@code SessionRepositoryFilter}, which needs the database. Its order is
 * fixed by {@code AuthTransportFilter.ORDER} and checked by the database-backed tests.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "spring.autoconfigure.exclude="
		+ "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
		+ "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration,"
		+ "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
		+ "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration,"
		+ "org.springframework.boot.session.jdbc.autoconfigure.JdbcSessionAutoConfiguration")
@AutoConfigureMockMvc
class ProfileAccessWiringTest {

	@MockitoBean
	JdbcTemplate jdbc;

	@MockitoBean
	PlatformTransactionManager transactions;

	@MockitoBean
	AuthSessionRepository sessions;

	@Autowired
	ServletWebServerApplicationContext context;

	@Autowired
	MockMvc mvc;

	/** Independent, ephemeral keys for this test context only. */
	@DynamicPropertySource
	static void rateLimitKey(DynamicPropertyRegistry registry) {
		SecureRandom random = new SecureRandom();
		for (String variable : List.of("PHARMASSIST_RATE_LIMIT_HMAC_KEY",
				TcknKeyPolicy.ENCRYPTION_VARIABLE, TcknKeyPolicy.LOOKUP_VARIABLE)) {
			byte[] key = new byte[32];
			random.nextBytes(key);
			registry.add(variable, () -> Base64.getEncoder().encodeToString(key));
		}
	}

	@AfterEach
	void reset() {
		org.mockito.Mockito.reset(sessions);
	}

	@org.junit.jupiter.api.Nested
	@org.springframework.context.annotation.Import(com.pharmassist.backend.profile.ProfileEncryptionServiceTest.TestKeys.class)
	class Wire {
		@MockitoBean TcknRepository registration;

		@Test
		void tomcatRejectsFixedAndChunkedReadBodies() throws Exception {
			var server = (TomcatWebServer) context.getWebServer();
			var app = (Context) server.getTomcat().getHost().findChildren()[0];
			var session = app.getManager().createSession(null).getSession();
			session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
					new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated("7", null,
							List.of(new SimpleGrantedAuthority("ROLE_PATIENT")))));
			when(sessions.find(session.getId())).thenReturn(Optional.of(
					new SessionAccount(7, "patient@example.com", "Test User", "PATIENT", true, Instant.now())));
			when(registration.isRegistered(7)).thenReturn(true);
			String cookie = app.getServletContext().getSessionCookieConfig().getName();
			try (var client = java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1).build()) {
				for (String path : List.of("", "/conditions", "/medications", "/demographics",
						"/allergies/active", "/allergies/excipient", "/catalog/dose-units", "/catalog/active-ingredients")) {
					for (String method : List.of("GET", "HEAD")) {
						for (String body : List.of("", " ", "{}", "{")) {
							var bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
							var publisher = body.equals("{") ? java.net.http.HttpRequest.BodyPublishers.ofInputStream(
									() -> new java.io.ByteArrayInputStream(bytes)) : java.net.http.HttpRequest.BodyPublishers.ofByteArray(bytes);
							var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(
									"http://127.0.0.1:" + server.getPort() + "/api/v1/profile" + path))
									.timeout(java.time.Duration.ofSeconds(5))
									.header("Cookie", (cookie == null ? "JSESSIONID" : cookie) + "=" + session.getId())
									.header("Content-Type", "application/json").method(method, publisher).build();
							org.mockito.Mockito.clearInvocations(jdbc);
							var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
							assertThat(response.statusCode()).as("%s %s [%s] %s", method, path, body, response.body())
									.isEqualTo(body.isEmpty() ? 200 : 400);
							assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
							if (!body.isEmpty()) org.mockito.Mockito.verifyNoInteractions(jdbc);
							if (method.equals("HEAD")) assertThat(response.body()).isEmpty();
							else if (!body.isEmpty()) assertThat(response.body()).contains("INVALID_REQUEST");
						}
					}
				}
			} finally {
				session.invalidate();
			}
		}
	}

	@Test
	void tomcatRunsTheProfileGateAfterSpringSecurityAndTheBodyLimitBeforeIt() {
		Context servletContext = (Context) ((TomcatWebServer) context.getWebServer()).getTomcat().getHost()
				.findChildren()[0];
		List<String> order = Arrays.stream(servletContext.findFilterMaps()).map(FilterMap::getFilterName).toList();
		assertThat(order).contains("authTransportFilter", "authRequestBodyLimitFilter", "springSecurityFilterChain",
				"profileAccessFilter");
		assertThat(order.indexOf("authTransportFilter")).isLessThan(order.indexOf("authRequestBodyLimitFilter"));
		assertThat(order.indexOf("authRequestBodyLimitFilter")).isLessThan(order.indexOf("springSecurityFilterChain"));
		assertThat(order.indexOf("springSecurityFilterChain")).isLessThan(order.indexOf("profileAccessFilter"));
	}

	@Test
	void theScanWiresExactlyOneTcknStatusAndItIsFailClosed(@Autowired ObjectProvider<TcknRegistrationStatus> statuses) {
		assertThat(context.getBeansOfType(TcknRegistrationStatus.class)).hasSize(1);
		assertThat(statuses.getIfUnique()).isSameAs(context.getBean(TcknRepository.class));
	}

	@Test
	void theProfileClockDoesNotReplaceTheAuthClock() {
		assertThat(context.getBean(Clock.class).getZone().getId()).isEqualTo("Z");
		assertThat(context.getBean("profileClock", Clock.class).getZone().getId()).isEqualTo("Europe/Istanbul");
	}

	@Test
	void registeredPatientCannotReadOrWriteWithoutProfileKeys() throws Exception {
		var session = AuthSecurityTestSupport.patient(context, 7);
		when(jdbc.queryForObject(org.mockito.ArgumentMatchers.contains("FROM patient_tckn"),
				org.mockito.ArgumentMatchers.eq(Integer.class), org.mockito.ArgumentMatchers.eq(7L))).thenReturn(1);
		mvc.perform(get(ProfileEndpoints.BASE).session(session))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("PROFILE_UNAVAILABLE"));
		mvc.perform(put(ProfileEndpoints.BASE + "/demographics").session(session).with(csrf().asHeader())
				.header("If-Match", "\"0\"").contentType("application/json")
				.content("""
						{"birthDate":null,"sex":null,"pregnant":false,"breastfeeding":null}
						"""))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("PROFILE_UNAVAILABLE"));
		assertThat(org.mockito.Mockito.mockingDetails(jdbc).getInvocations()).isNotEmpty()
				.allSatisfy(call -> assertThat(call.getArgument(0, String.class)).contains("FROM patient_tckn"));
	}

	@Test
	void withoutRegisteredTcknAValidPatientSessionIsRefused() throws Exception {
		MockHttpSession session = new MockHttpSession();
		session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
				new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated("7", null,
						List.of(new SimpleGrantedAuthority("ROLE_PATIENT")))));
		when(sessions.find(session.getId())).thenReturn(Optional.of(
				new SessionAccount(7, "patient@example.com", "Test User", "PATIENT", true, Instant.now())));
		mvc.perform(get("/api/v1/profile").session(session)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("TCKN_REQUIRED"));
		mvc.perform(get("/api/v1/profile/anything").session(session)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("TCKN_REQUIRED"));
	}
}
