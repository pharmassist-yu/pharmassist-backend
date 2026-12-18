package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.pharmassist.backend.medication.ConditionCatalog;
import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;

/**
 * SCRUM-132, SCRUM-130 and SCRUM-133 against the disposable V7 schema: registration, web and native login, rotation,
 * logout, the 30-minute idle deadline, activity renewal, inactive accounts and persistent rate limits.
 * Not transactional: Spring Session commits in its own transactions, so rows are removed after each test.
 */
@IsolatedDatabaseTest
@AutoConfigureMockMvc
// Reuse the existing ephemeral test key fixture. No external key service or production secrets.
@org.springframework.context.annotation.Import(com.pharmassist.backend.profile.ProfileEncryptionServiceTest.TestKeys.class)
@ExtendWith(OutputCaptureExtension.class)
class AuthenticationFlowTest {

	private static final String PASSWORD = "mavi bisiklet ve kırmızı kapı";
	private static final String WRONG_PASSWORD = "yeşil bisiklet ve mavi kapı";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AuthSessionRepository sessions;

	@Autowired
	AuthRateLimitRepository rateLimits;

	@MockitoBean
	ConditionCatalog conditions;

	private final List<Runnable> catalogCleanup = new ArrayList<>();
	private final List<String> emails = new ArrayList<>();
	private final List<String> syntheticIngredients = new ArrayList<>();
	private String ip;

	@BeforeEach
	void isolate() {
		ip = "10." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(256) + "."
				+ ThreadLocalRandom.current().nextInt(1, 255);
		jdbc.update("DELETE FROM auth_rate_limit");
	}

	@AfterEach
	void removeSyntheticRows() {
		for (String email : emails) {
			for (String table : List.of("patient_profile_entry", "patient_profile_list_state", "patient_health_profile")) {
				jdbc.update("DELETE p FROM " + table + " p JOIN user_account u ON u.account_id=p.account_id WHERE u.email=?", email);
			}
			jdbc.update("""
					DELETE s FROM spring_session s
					JOIN auth_session_activity a ON a.session_primary_id = s.primary_id
					JOIN user_account u ON u.account_id = a.account_id
					WHERE u.email = ?
					""", email);
			jdbc.update("""
                    DELETE t FROM patient_tckn t
                    JOIN user_account u ON u.account_id = t.account_id
                    WHERE u.email = ?
                    """, email);
            jdbc.update("""
                    DELETE r FROM tckn_rate_limit r
                    JOIN user_account u ON u.account_id = r.account_id
                    WHERE u.email = ?
                    """, email);
            jdbc.update("DELETE FROM user_account WHERE email = ?", email);
		}
		for (Runnable cleanup : catalogCleanup.reversed()) {
			cleanup.run();
		}
		for (String ingredient : syntheticIngredients) {
			jdbc.update("DELETE FROM active_ingredient WHERE standard_name=?", ingredient);
		}
		jdbc.update("DELETE FROM spring_session WHERE principal_name IS NULL");
		jdbc.update("DELETE FROM auth_rate_limit");
	}

	// ---- Registration ----

	@Test
	void registrationStoresAnActivePatientWithAnArgon2idHashAndCreatesNoSession() throws Exception {
		String email = email();
		MockHttpServletResponse response = register("Gül Test", "  " + email.toUpperCase() + " ", PASSWORD)
				.andExpect(status().isCreated()).andReturn().getResponse();
		assertThat(response.getHeader(AuthTransport.TOKEN_HEADER)).isNull();
		assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).isNull();

		var row = jdbc.queryForMap("SELECT email, full_name, password_hash, role, account_status, deactivated_at "
				+ "FROM user_account WHERE email = ?", email);
		assertThat(row.get("email")).isEqualTo(email);
		assertThat(row.get("full_name")).isEqualTo("Gül Test");
		assertThat(row.get("role")).isEqualTo("PATIENT");
		assertThat(row.get("account_status")).isEqualTo("ACTIVE");
		assertThat(row.get("deactivated_at")).isNull();
		assertThat((String) row.get("password_hash")).startsWith("$argon2id$v=19$m=19456,t=2,p=1$")
				.doesNotContain(PASSWORD);
		assertThat(count("SELECT COUNT(*) FROM auth_session_activity a JOIN user_account u "
				+ "ON u.account_id = a.account_id WHERE u.email = ?", email)).isZero();

		String second = email();
		register("Test User", second, PASSWORD).andExpect(status().isCreated());
		assertThat(hashOf(second)).isNotEqualTo(hashOf(email));
	}

	@Test
	void aClientSuppliedRoleIsRejectedAndNothingIsStored() throws Exception {
		String email = email();
		mvc.perform(nativeJson(post(AuthEndpoints.REGISTER), """
				{"fullName":"Test User","email":"%s","password":"%s","role":"ADMIN"}""".formatted(email, PASSWORD)))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		assertThat(count("SELECT COUNT(*) FROM user_account WHERE email = ?", email)).isZero();
	}

	@Test
	void aDuplicateEmailInAnyCaseIsAGenericConflict() throws Exception {
		String email = email();
		register("Test User", email, PASSWORD).andExpect(status().isCreated());
		String body = register("Other User", email.toUpperCase(), "başka bir uzun parola cümlesi")
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REGISTRATION_CONFLICT"))
				.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(body).doesNotContainIgnoringCase(email).doesNotContain("Test User");
		assertThat(count("SELECT COUNT(*) FROM user_account WHERE email = ?", email)).isEqualTo(1);
	}

	// ---- Web transport ----

	@Test
	void webLoginRotatesTheSessionAndUsesOnlyAStrictHostOnlyCookie() throws Exception {
		String email = registered();
		WebSession anonymous = csrf(null);
		assertThat(sessionExists(anonymous.sessionId())).isTrue();

		MvcResult login = mvc.perform(webJson(post(AuthEndpoints.LOGIN), anonymous, loginBody(email, PASSWORD)))
				.andExpect(status().isOk()).andExpect(jsonPath("$.role").value("PATIENT"))
				.andExpect(jsonPath("$.tcknRegistered").value(false)).andExpect(jsonPath("$.userId").isNotEmpty())
				.andReturn();
		MockHttpServletResponse response = login.getResponse();
		assertThat(response.getHeader(AuthTransport.TOKEN_HEADER)).isNull();
		assertThat(response.getContentAsString()).doesNotContain(anonymous.sessionId());
		String setCookie = response.getHeader(HttpHeaders.SET_COOKIE);
		assertThat(setCookie).contains("; Path=/").contains("; Secure").contains("; HttpOnly")
				.contains("; SameSite=Strict").doesNotContainIgnoringCase("Domain=").doesNotContainIgnoringCase("Max-Age");
		WebSession authenticated = WebSession.from(setCookie, null);

		// Rotation: the anonymous session is gone and a new primary and session ID were issued.
		assertThat(authenticated.sessionId()).isNotEqualTo(anonymous.sessionId());
		assertThat(sessionExists(anonymous.sessionId())).isFalse();
		assertThat(jdbc.queryForObject("SELECT principal_name FROM spring_session WHERE session_id = ?", String.class,
				authenticated.sessionId())).isEqualTo(Long.toString(accountId(email)));
		assertThat(activityOf(authenticated.sessionId())).isNotNull();

		mvc.perform(get(AuthEndpoints.ME).cookie(authenticated.cookie())).andExpect(status().isOk())
				.andExpect(jsonPath("$.email").value(email)).andExpect(jsonPath("$.fullName").value("Test User"))
				.andExpect(jsonPath("$.role").value("PATIENT"));
		mvc.perform(get(AuthEndpoints.ME).cookie(anonymous.cookie())).andExpect(status().isUnauthorized());

		// The pre-login CSRF token died with the anonymous session; the client must fetch a new one.
		mvc.perform(post(AuthEndpoints.ACTIVITY).cookie(authenticated.cookie())
				.header(anonymous.headerName(), anonymous.token()).with(remote())).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("CSRF_INVALID"));
		WebSession refreshed = csrf(authenticated);
		mvc.perform(post(AuthEndpoints.ACTIVITY).cookie(refreshed.cookie())
				.header(refreshed.headerName(), refreshed.token()).with(remote())).andExpect(status().isNoContent());
	}

	@Test
	void ipv6ClientsShareOneLimitPerSlash64() throws Exception {
		for (int i = 0; i < RateLimitScope.LOGIN_IP.maxAttempts; i++) {
			ip = "2001:db8:10:20::" + Integer.toHexString(i + 1);
			login(email(), WRONG_PASSWORD).andExpect(status().isUnauthorized());
		}
		ip = "2001:db8:10:20:ffff::1";
		login(registered(), PASSWORD).andExpect(status().isTooManyRequests());
	}

	@Test
	void webLoginWithoutCsrfIsRejected() throws Exception {
		String email = registered();
		mvc.perform(webJson(post(AuthEndpoints.LOGIN), null, loginBody(email, PASSWORD)))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
		WebSession anonymous = csrf(null);
		mvc.perform(webJson(post(AuthEndpoints.LOGIN), anonymous.withoutToken(), loginBody(email, PASSWORD)))
				.andExpect(status().isForbidden());
	}

	@Test
	void webLogoutRequiresCsrfRevokesTheSessionAndExpiresTheCookie() throws Exception {
		WebSession session = webLogin(registered());
		mvc.perform(post(AuthEndpoints.LOGOUT).cookie(session.cookie()).with(remote()))
				.andExpect(status().isForbidden());
		assertThat(sessionExists(session.sessionId())).isTrue();

		// The pre-login token was replaced; a token fetched after login is required.
		WebSession refreshed = csrf(session);
		assertThat(refreshed.sessionId()).isEqualTo(session.sessionId());
		mvc.perform(post(AuthEndpoints.LOGOUT).cookie(refreshed.cookie()).header(refreshed.headerName(), refreshed.token())
				.with(remote())).andExpect(status().isNoContent())
				.andExpect(header().string(HttpHeaders.SET_COOKIE,
						org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.startsWith(AuthTransport.SESSION_COOKIE + "=;"),
								org.hamcrest.Matchers.containsString("Max-Age=0"))));
		assertThat(sessionExists(session.sessionId())).isFalse();
		mvc.perform(get(AuthEndpoints.ME).cookie(session.cookie())).andExpect(status().isUnauthorized());
	}

	// ---- Anonymous sessions (GET /csrf) ----

	@Test
	void csrfCreatesOneAnonymousSessionAndThenReusesIt() throws Exception {
		long before = anonymousSessions();
		WebSession anonymous = csrf(null);
		assertThat(sessionExists(anonymous.sessionId())).isTrue();
		assertThat(csrfTokenStored(anonymous.sessionId())).isTrue();

		WebSession again = csrf(anonymous);
		assertThat(again.sessionId()).isEqualTo(anonymous.sessionId());
		assertThat(anonymousSessions()).isEqualTo(before + 1);
		assertThat(anonymousSessionAttempts()).isEqualTo(1);

		// Both masked tokens belong to the one stored token; the refreshed one is accepted for login.
		mvc.perform(webJson(post(AuthEndpoints.LOGIN), again, loginBody(registered(), PASSWORD)))
				.andExpect(status().isOk());
	}

	@Test
	void cookieLessWebRequestsThatFailCsrfCreateNoSession() throws Exception {
		long before = anonymousSessions();
		MockHttpServletResponse login = mvc.perform(webJson(post(AuthEndpoints.LOGIN), null,
				loginBody(email(), PASSWORD))).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("CSRF_INVALID")).andReturn().getResponse();
		assertThat(login.getHeader(HttpHeaders.SET_COOKIE)).isNull();
		mvc.perform(webJson(post(AuthEndpoints.REGISTER), null, "{}")).andExpect(status().isForbidden());
		mvc.perform(post(AuthEndpoints.LOGOUT).with(remote())).andExpect(status().isForbidden());
		mvc.perform(post(AuthEndpoints.ACTIVITY).with(remote())).andExpect(status().isForbidden());
		mvc.perform(post("/api/v1/auth/unknown").with(remote())).andExpect(status().isForbidden());
		assertThat(anonymousSessions()).isEqualTo(before);
		assertThat(anonymousSessionAttempts()).isZero();
	}

	@Test
	void nativeCsrfRequestsCreateNoSessionAndLeaveTheNativeSessionUnchanged() throws Exception {
		long before = anonymousSessions();
		MockHttpServletResponse refused = mvc.perform(get(AuthEndpoints.CSRF)
				.header(AuthTransport.TRANSPORT_HEADER, AuthTransport.NATIVE_TRANSPORT).with(remote()))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CSRF_NOT_APPLICABLE"))
				.andExpect(jsonPath("$.token").doesNotExist()).andReturn().getResponse();
		assertThat(refused.getHeader(AuthTransport.TOKEN_HEADER)).isNull();
		assertThat(refused.getHeader(HttpHeaders.SET_COOKIE)).isNull();
		assertThat(anonymousSessions()).isEqualTo(before);

		String token = nativeLogin(registered());
		mvc.perform(get(AuthEndpoints.CSRF).header(AuthTransport.TOKEN_HEADER, token).with(remote()))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CSRF_NOT_APPLICABLE"))
				.andExpect(header().doesNotExist(AuthTransport.TOKEN_HEADER));
		assertThat(csrfTokenStored(token)).isFalse();
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, token)).andExpect(status().isOk());
		assertThat(anonymousSessionAttempts()).isZero();
	}

	@Test
	void anonymousSessionCreationIsLimitedPerIpWithoutBlockingExistingSessions() throws Exception {
		WebSession first = csrf(null);
		for (int i = 1; i < RateLimitScope.ANONYMOUS_SESSION_IP.maxAttempts; i++) {
			csrf(null);
		}
		long before = anonymousSessions();
		MockHttpServletResponse refused = mvc.perform(get(AuthEndpoints.CSRF).with(remote()))
				.andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("RATE_LIMITED"))
				.andExpect(jsonPath("$.token").doesNotExist()).andReturn().getResponse();
		assertThat(Long.parseLong(refused.getHeader(HttpHeaders.RETRY_AFTER))).isBetween(890L, 900L);
		assertThat(refused.getHeader(HttpHeaders.SET_COOKIE)).isNull();
		assertThat(anonymousSessions()).isEqualTo(before);

		// A browser that already has a session keeps working: token refresh, login and a token after login.
		WebSession reused = csrf(first);
		assertThat(reused.sessionId()).isEqualTo(first.sessionId());
		String setCookie = mvc.perform(webJson(post(AuthEndpoints.LOGIN), reused, loginBody(registered(), PASSWORD)))
				.andExpect(status().isOk()).andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
		WebSession authenticated = csrf(WebSession.from(setCookie, null));
		mvc.perform(post(AuthEndpoints.ACTIVITY).cookie(authenticated.cookie())
				.header(authenticated.headerName(), authenticated.token()).with(remote()))
				.andExpect(status().isNoContent());
		assertThat(anonymousSessions()).isEqualTo(before - 1); // The login rotated the anonymous session away.

		ip = "10.254.0.1"; // Another IP is not affected.
		assertThat(sessionExists(csrf(null).sessionId())).isTrue();
	}

	@Test
	void concurrentRequestsCannotCreateMoreAnonymousSessionsThanTheLimit() throws Exception {
		int limit = RateLimitScope.ANONYMOUS_SESSION_IP.maxAttempts;
		long before = anonymousSessions();
		var address = remote();
		ExecutorService pool = Executors.newFixedThreadPool(10);
		List<MockHttpServletResponse> responses = new ArrayList<>();
		try {
			List<Future<MockHttpServletResponse>> results = new ArrayList<>();
			for (int i = 0; i < limit + 10; i++) {
				results.add(pool.submit(() -> mvc.perform(get(AuthEndpoints.CSRF).with(address)).andReturn().getResponse()));
			}
			for (Future<MockHttpServletResponse> result : results) {
				responses.add(result.get());
			}
		}
		finally {
			pool.shutdownNow();
		}
		List<String> created = new ArrayList<>();
		for (MockHttpServletResponse response : responses) {
			if (response.getStatus() == 200) {
				created.add(WebSession.from(response.getHeader(HttpHeaders.SET_COOKIE), null).sessionId());
			}
			else {
				assertThat(response.getStatus()).isEqualTo(429);
				assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).isNull();
			}
		}
		assertThat(created).hasSize(limit).doesNotHaveDuplicates();
		assertThat(created).allMatch(this::sessionExists);
		assertThat(anonymousSessions()).isEqualTo(before + limit);
	}

	// ---- Request size ----

	@Test
	void oversizedBodiesAreRefusedBeforeRateLimitsSessionsAndStorage() throws Exception {
		long before = anonymousSessions();
		byte[] oversized = AuthRequestBodyLimitFilterTest.jsonOfSize(AuthRequestBodyLimitFilter.MAX_BODY_BYTES + 1);
		mvc.perform(post(AuthEndpoints.LOGIN).header(AuthTransport.TRANSPORT_HEADER, AuthTransport.NATIVE_TRANSPORT)
				.contentType(MediaType.APPLICATION_JSON).content(oversized).with(remote()))
				.andExpect(status().is(413)).andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
		MockHttpServletResponse web = mvc.perform(post(AuthEndpoints.REGISTER).contentType(MediaType.APPLICATION_JSON)
				.content(oversized).with(remote())).andExpect(status().is(413)).andReturn().getResponse();
		assertThat(web.getHeader(HttpHeaders.SET_COOKIE)).isNull();
		assertThat(count("SELECT COUNT(*) FROM auth_rate_limit WHERE attempt_count >= ?", 0)).isZero();
		assertThat(anonymousSessions()).isEqualTo(before);

		// A real login body is far below the limit and works as before.
		login(registered(), PASSWORD).andExpect(status().isOk());
	}

	// ---- Native transport ----

	@Test
	void nativeLoginUsesOnlyTheTokenHeaderAndNeedsNoCsrf() throws Exception {
		String email = registered();
		MockHttpServletResponse login = mvc.perform(nativeJson(post(AuthEndpoints.LOGIN), loginBody(email, PASSWORD)))
				.andExpect(status().isOk()).andReturn().getResponse();
		String token = login.getHeader(AuthTransport.TOKEN_HEADER);
		assertThat(token).isNotBlank();
		assertThat(login.getHeader(HttpHeaders.SET_COOKIE)).isNull();
		assertThat(login.getContentAsString()).doesNotContain(token);

		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, token)).andExpect(status().isOk())
				.andExpect(jsonPath("$.email").value(email));
		mvc.perform(post(AuthEndpoints.ACTIVITY).header(AuthTransport.TOKEN_HEADER, token))
				.andExpect(status().isNoContent());
		mvc.perform(post(AuthEndpoints.LOGOUT).header(AuthTransport.TOKEN_HEADER, token))
				.andExpect(status().isNoContent()).andExpect(header().string(AuthTransport.TOKEN_HEADER, ""));
		assertThat(sessionExists(token)).isFalse();
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, token))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void aNativeLoginThatSendsItsCurrentTokenRevokesItAndIssuesANewOne() throws Exception {
		String email = registered();
		String tokenA = nativeLogin(email);
		long accountSessions = count("SELECT COUNT(*) FROM auth_session_activity a JOIN user_account u "
				+ "ON u.account_id = a.account_id WHERE u.email = ?", email);

		String tokenB = mvc.perform(nativeJson(post(AuthEndpoints.LOGIN), loginBody(email, PASSWORD))
				.header(AuthTransport.TOKEN_HEADER, tokenA)).andExpect(status().isOk())
				.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE)).andReturn().getResponse()
				.getHeader(AuthTransport.TOKEN_HEADER);

		assertThat(tokenB).isNotBlank().isNotEqualTo(tokenA);
		assertThat(sessionExists(tokenA)).isFalse();
		assertThat(sessionExists(tokenB)).isTrue();
		// Rotation replaces the session: the account still has exactly as many sessions as before.
		assertThat(count("SELECT COUNT(*) FROM auth_session_activity a JOIN user_account u "
				+ "ON u.account_id = a.account_id WHERE u.email = ?", email)).isEqualTo(accountSessions);
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, tokenB)).andExpect(status().isOk())
				.andExpect(jsonPath("$.email").value(email));
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, tokenA))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
	}

	@Test
	void aSecondLoginRevokesNothingElseButIssuesANewNativeSession() throws Exception {
		String email = registered();
		String first = nativeLogin(email);
		String second = nativeLogin(email);
		assertThat(second).isNotEqualTo(first);
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, first)).andExpect(status().isOk());
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, second)).andExpect(status().isOk());
	}

	@Test
	void mixedTransportIsRejectedBeforeAnySessionIsUsed() throws Exception {
		String email = registered();
		WebSession web = webLogin(email);
		String token = nativeLogin(email);
		mvc.perform(get(AuthEndpoints.ME).cookie(web.cookie()).header(AuthTransport.TOKEN_HEADER, token))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MIXED_AUTH_TRANSPORT"));
		mvc.perform(post(AuthEndpoints.LOGOUT).cookie(web.cookie()).header(AuthTransport.TOKEN_HEADER, token))
				.andExpect(status().isBadRequest());
		assertThat(sessionExists(web.sessionId())).isTrue();
		assertThat(sessionExists(token)).isTrue();
	}

	// ---- Idle deadline ----

	@Test
	void meCsrfAndPollingDoNotRenewTheDeadlineButActivityDoes() throws Exception {
		WebSession session = webLogin(registered());
		Instant tenMinutesAgo = setLastActivity(session.sessionId(), Duration.ofMinutes(10));

		mvc.perform(get(AuthEndpoints.ME).cookie(session.cookie())).andExpect(status().isOk());
		mvc.perform(get(AuthEndpoints.ME).cookie(session.cookie())).andExpect(status().isOk());
		WebSession refreshed = csrf(session);
		assertThat(activityOf(session.sessionId())).isEqualTo(tenMinutesAgo);

		Instant before = Instant.now().minusSeconds(1);
		mvc.perform(post(AuthEndpoints.ACTIVITY).cookie(refreshed.cookie()).header(refreshed.headerName(),
				refreshed.token())).andExpect(status().isNoContent());
		assertThat(activityOf(session.sessionId())).isAfter(before);
	}

	@Test
	void webActivityRequiresCsrf() throws Exception {
		WebSession session = webLogin(registered());
		Instant fiveMinutesAgo = setLastActivity(session.sessionId(), Duration.ofMinutes(5));
		mvc.perform(post(AuthEndpoints.ACTIVITY).cookie(session.cookie())).andExpect(status().isForbidden());
		assertThat(activityOf(session.sessionId())).isEqualTo(fiveMinutesAgo);
	}

	@Test
	void aSessionIdleFor29Minutes59SecondsIsStillValid() throws Exception {
		String token = nativeLogin(registered());
		setLastActivity(token, Duration.parse("PT29M59S"));
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, token)).andExpect(status().isOk());
	}

	@Test
	void aSessionIdleFor30MinutesIsRevokedAndRejected() throws Exception {
		String token = nativeLogin(registered());
		setLastActivity(token, Duration.ofMinutes(30));
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, token))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_EXPIRED"))
				.andExpect(header().string(AuthTransport.TOKEN_HEADER, ""));
		assertThat(sessionExists(token)).isFalse();
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, token))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
	}

	@Test
	void anExpiredSessionCannotBeRenewedByActivity() throws Exception {
		WebSession session = webLogin(registered());
		WebSession refreshed = csrf(session);
		setLastActivity(session.sessionId(), Duration.ofMinutes(31));
		mvc.perform(post(AuthEndpoints.ACTIVITY).cookie(refreshed.cookie()).header(refreshed.headerName(),
				refreshed.token())).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
		assertThat(sessionExists(session.sessionId())).isFalse();
	}

	@Test
	void renewalIsAtomicForwardOnlyAndRefusesExpiredSessions() throws Exception {
		String email = registered();
		String token = nativeLogin(email);
		long accountId = accountId(email);
		Instant now = Instant.now();
		Instant tenMinutesAgo = setLastActivity(token, Duration.ofMinutes(10));

		// An older server time never moves the deadline backwards.
		assertThat(sessions.renew(token, accountId, now.minus(Duration.ofMinutes(20)))).isTrue();
		assertThat(activityOf(token)).isEqualTo(tenMinutesAgo);
		// Wrong account: not renewed.
		assertThat(sessions.renew(token, accountId + 1_000_000, now)).isFalse();
		assertThat(activityOf(token)).isEqualTo(tenMinutesAgo);
		// Exactly 30 minutes after the last activity: expired, not renewed.
		assertThat(sessions.renew(token, accountId, tenMinutesAgo.plus(Duration.ofMinutes(30)))).isFalse();
		assertThat(activityOf(token)).isEqualTo(tenMinutesAgo);

		ExecutorService pool = Executors.newFixedThreadPool(8);
		try {
			List<Future<Boolean>> results = new ArrayList<>();
			for (int i = 0; i < 16; i++) {
				Instant at = now.plusMillis(i);
				results.add(pool.submit((Callable<Boolean>) () -> sessions.renew(token, accountId, at)));
			}
			for (Future<Boolean> result : results) {
				assertThat(result.get()).isTrue();
			}
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(activityOf(token)).isEqualTo(AuthTime.micros(now.plusMillis(15)));
	}

	// ---- Account status ----

	@Test
	void anInactiveAccountLosesItsSessionsAndGetsTheGenericLoginError() throws Exception {
		String email = registered();
		String token = nativeLogin(email);
		jdbc.update("UPDATE user_account SET account_status = 'INACTIVE', deactivated_at = UTC_TIMESTAMP(6) "
				+ "WHERE email = ?", email);

		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, token))
				.andExpect(status().isUnauthorized());
		assertThat(sessionExists(token)).isFalse();

		String inactive = loginFailureBody(email, PASSWORD);
		String wrong = loginFailureBody(registered(), WRONG_PASSWORD);
		String unknown = loginFailureBody(email(), PASSWORD);
		assertThat(inactive).isEqualTo(wrong).isEqualTo(unknown)
				.isEqualTo("{\"code\":\"INVALID_CREDENTIALS\",\"message\":\"Email veya parola hatalı.\",\"field\":null}");
	}

	// ---- Rate limits ----

	@Test
	void fiveFailuresBlockTheAccountFor15MinutesEvenForTheRightPassword() throws Exception {
		String email = registered();
		for (int i = 0; i < 5; i++) {
			login(email, WRONG_PASSWORD).andExpect(status().isUnauthorized());
		}
		ip = "10.250.0.1"; // A different IP does not lift an account block.
		long retryAfter = Long.parseLong(login(email, PASSWORD).andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.code").value("RATE_LIMITED")).andReturn().getResponse()
				.getHeader(HttpHeaders.RETRY_AFTER));
		assertThat(retryAfter).isBetween(890L, 900L);

		// Subjects are HMAC values: neither the email nor the IP is stored.
		for (var row : jdbc.queryForList("SELECT subject_hash FROM auth_rate_limit")) {
			byte[] subject = (byte[]) row.get("subject_hash");
			assertThat(subject).hasSize(32);
			assertThat(new String(subject, StandardCharsets.ISO_8859_1)).doesNotContain(email).doesNotContain("10.");
		}

		// When the block ends, the right password works and the account count is reset.
		jdbc.update("UPDATE auth_rate_limit SET blocked_until = ? WHERE limit_scope = 'LOGIN_ACCOUNT'",
				AuthTime.toDb(Instant.now().minusSeconds(1)));
		login(email, PASSWORD).andExpect(status().isOk());
		assertThat(count("SELECT COUNT(*) FROM auth_rate_limit WHERE limit_scope = ?", "LOGIN_ACCOUNT")).isZero();
	}

	@Test
	void aSuccessfulLoginResetsTheAccountFailureCount() throws Exception {
		String email = registered();
		for (int i = 0; i < 4; i++) {
			login(email, WRONG_PASSWORD).andExpect(status().isUnauthorized());
		}
		login(email, PASSWORD).andExpect(status().isOk());
		for (int i = 0; i < 4; i++) {
			login(email, WRONG_PASSWORD).andExpect(status().isUnauthorized());
		}
		login(email, PASSWORD).andExpect(status().isOk());
	}

	@Test
	void unknownAccountsAreLimitedLikeExistingOnes() throws Exception {
		String unknown = email();
		for (int i = 0; i < 5; i++) {
			login(unknown, PASSWORD).andExpect(status().isUnauthorized());
		}
		login(unknown, PASSWORD).andExpect(status().isTooManyRequests());
	}

	@Test
	void oneIpIsBlockedAfter20FailuresAcrossAccounts() throws Exception {
		for (int i = 0; i < RateLimitScope.LOGIN_IP.maxAttempts; i++) {
			login(email(), WRONG_PASSWORD).andExpect(status().isUnauthorized());
		}
		String email = registered();
		login(email, PASSWORD).andExpect(status().isTooManyRequests());
		ip = "10.251.0.1";
		login(email, PASSWORD).andExpect(status().isOk());
	}

	@Test
	void concurrentFailuresCannotExceedTheAccountLimit() throws Exception {
		String email = registered();
		ExecutorService pool = Executors.newFixedThreadPool(10);
		List<Integer> statuses = new ArrayList<>();
		try {
			List<Future<Integer>> results = new ArrayList<>();
			for (int i = 0; i < 10; i++) {
				String address = "10.252.0." + (i + 1);
				results.add(pool.submit(() -> mvc.perform(nativeJson(post(AuthEndpoints.LOGIN),
						loginBody(email, WRONG_PASSWORD)).with(request -> {
							request.setRemoteAddr(address);
							return request;
						})).andReturn().getResponse().getStatus()));
			}
			for (Future<Integer> result : results) {
				statuses.add(result.get());
			}
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(statuses.stream().filter(code -> code == 401).count()).isEqualTo(5);
		assertThat(statuses.stream().filter(code -> code == 429).count()).isEqualTo(5);
	}

	@Test
	void registrationIsLimitedTo10AttemptsPerIp() throws Exception {
		for (int i = 0; i < RateLimitScope.REGISTER_IP.maxAttempts; i++) {
			register("Test User", email(), PASSWORD).andExpect(status().isCreated());
		}
		String blocked = email();
		register("Test User", blocked, PASSWORD).andExpect(status().isTooManyRequests())
				.andExpect(header().exists(HttpHeaders.RETRY_AFTER));
		assertThat(count("SELECT COUNT(*) FROM user_account WHERE email = ?", blocked)).isZero();
	}

	@Test
	void cleanupDeletesOnlyExpiredUnblockedWindowsThroughTheWindowIndex() {
		Instant now = AuthTime.micros(Instant.now());
		Instant cutoff = now.minus(RateLimitScope.WINDOW);
		rateLimitRow("expired", cutoff.minusSeconds(1), null);
		rateLimitRow("expired-at-cutoff", cutoff, null);
		rateLimitRow("block-ended", cutoff.minusSeconds(600), now.minusSeconds(1));
		rateLimitRow("still-blocked", cutoff.minusSeconds(600), now.plusSeconds(60));
		rateLimitRow("live", cutoff.plusSeconds(1), null);

		assertThat(rateLimits.deleteExpired(cutoff, now)).isEqualTo(3);
		assertThat(jdbc.queryForList("SELECT CAST(attempt_count AS CHAR) FROM auth_rate_limit ORDER BY attempt_count",
				String.class)).containsExactly("4", "5");

		var plan = jdbc.queryForMap("EXPLAIN " + AuthRateLimitRepository.DELETE_EXPIRED, AuthTime.toDb(cutoff),
				AuthTime.toDb(now));
		assertThat(plan.get("key")).isEqualTo("ix_auth_rate_limit_window_started_at");
		assertThat(plan.get("type")).isEqualTo("range");
	}

	/** The attempt count identifies the row: 1-3 expire, 4 is still blocked, 5 is live. */
	private void rateLimitRow(String subject, Instant windowStartedAt, Instant blockedUntil) {
		int marker = List.of("expired", "expired-at-cutoff", "block-ended", "still-blocked", "live").indexOf(subject) + 1;
		jdbc.update("""
				INSERT INTO auth_rate_limit (limit_scope, subject_hash, window_started_at, attempt_count, blocked_until)
				VALUES ('LOGIN_IP', UNHEX(SHA2(?, 256)), ?, ?, ?)
				""", subject, AuthTime.toDb(windowStartedAt), marker,
				blockedUntil == null ? null : AuthTime.toDb(blockedUntil));
	}

	// ---- Logging ----

	@Test
	void credentialsAndSessionIdsNeverAppearInTheLog(CapturedOutput output) throws Exception {
		String email = registered();
		String token = nativeLogin(email);
		login(email, WRONG_PASSWORD).andExpect(status().isUnauthorized());
		WebSession web = webLogin(email);
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, token)).andExpect(status().isOk());
		register("Other User", email, PASSWORD).andExpect(status().isConflict());
		assertThat(output.getAll()).doesNotContain(PASSWORD).doesNotContain(WRONG_PASSWORD).doesNotContain(email)
				.doesNotContain(token).doesNotContain(web.sessionId()).doesNotContain(web.cookie().getValue())
				.doesNotContain("$argon2id$");
	}


    // ---- SCRUM-130 TCKN registration ----

    // Artificial checksum fixtures, not verified government identities.
    private static final String FIRST_TCKN = "10000000146";
    private static final String SECOND_TCKN = "19000000088";

    @Test
    void webTcknRegistrationUpdatesPersistedStatus()
            throws Exception {

        String email = registered();

        WebSession session = csrf(webLogin(email));

        mvc.perform(get(AuthEndpoints.ME)
                .cookie(session.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcknRegistered")
                        .value(false));

        mvc.perform(get("/api/v1/profile")
                .cookie(session.cookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("TCKN_REQUIRED"));

        mvc.perform(webJson(
                put(AuthEndpoints.TCKN),
                session,
                tcknBody(FIRST_TCKN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcknRegistered")
                        .value(true));

        mvc.perform(get(AuthEndpoints.ME)
                .cookie(session.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcknRegistered")
                        .value(true));

        // The catalog is gated by registration but needs no profile encryption key.
        mvc.perform(get("/api/v1/profile/catalog/dose-units")
                .cookie(session.cookie()))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/profile/unmapped")
                .cookie(session.cookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("FORBIDDEN"));

        assertThat(tcknRecords(email)).isEqualTo(1);
        assertThat(tcknAttempts(email)).isEqualTo(1);
    }

    @Test
    void nativeTcknRegistrationSurvivesLogoutAndLogin()
            throws Exception {

        String email = registered();

        String token = mvc.perform(nativeJson(
                post(AuthEndpoints.LOGIN),
                loginBody(email, PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcknRegistered")
                        .value(false))
                .andReturn().getResponse()
                .getHeader(AuthTransport.TOKEN_HEADER);

        assertThat(token).isNotBlank();

        mvc.perform(nativeTckn(token, FIRST_TCKN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcknRegistered")
                        .value(true))
                .andExpect(header().doesNotExist(
                        HttpHeaders.SET_COOKIE));

        mvc.perform(post(AuthEndpoints.LOGOUT)
                .header(AuthTransport.TOKEN_HEADER, token))
                .andExpect(status().isNoContent());

        mvc.perform(get(AuthEndpoints.ME)
                .header(AuthTransport.TOKEN_HEADER, token))
                .andExpect(status().isUnauthorized());

        String freshToken = mvc.perform(nativeJson(
                post(AuthEndpoints.LOGIN),
                loginBody(email, PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcknRegistered")
                        .value(true))
                .andReturn().getResponse()
                .getHeader(AuthTransport.TOKEN_HEADER);

        assertThat(freshToken)
                .isNotBlank()
                .isNotEqualTo(token);

        mvc.perform(get(AuthEndpoints.ME)
                .header(AuthTransport.TOKEN_HEADER, freshToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcknRegistered")
                        .value(true));

        assertThat(tcknRecords(email)).isEqualTo(1);
    }

    @Test
    void missingOrInvalidWebCsrfDoesNotConsumeTcknAttempt()
            throws Exception {

        String email = registered();

        WebSession session = csrf(webLogin(email));

        mvc.perform(webJson(
                put(AuthEndpoints.TCKN),
                session.withoutToken(),
                tcknBody(FIRST_TCKN)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("CSRF_INVALID"));

        mvc.perform(put(AuthEndpoints.TCKN)
                .cookie(session.cookie())
                .header(session.headerName(), "invalid-csrf")
                .contentType(MediaType.APPLICATION_JSON)
                .content(tcknBody(FIRST_TCKN)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("CSRF_INVALID"));

        assertThat(tcknRecords(email)).isZero();
        assertThat(tcknAttempts(email)).isZero();

        mvc.perform(webJson(
                put(AuthEndpoints.TCKN),
                session,
                tcknBody(FIRST_TCKN)))
                .andExpect(status().isOk());

        assertThat(tcknRecords(email)).isEqualTo(1);
        assertThat(tcknAttempts(email)).isEqualTo(1);
    }

    @Test
    void anotherPatientCannotReuseIdentifierOrUnlockProfile()
            throws Exception {

        String owner = registered();
        String other = registered();

        String ownerToken = nativeLogin(owner);
        String otherToken = nativeLogin(other);

        mvc.perform(nativeTckn(ownerToken, FIRST_TCKN))
                .andExpect(status().isOk());

        mvc.perform(nativeTckn(otherToken, FIRST_TCKN))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code")
                        .value("TCKN_REGISTRATION_CONFLICT"));

        mvc.perform(get(AuthEndpoints.ME)
                .header(AuthTransport.TOKEN_HEADER, otherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcknRegistered")
                        .value(false));

        mvc.perform(get("/api/v1/profile")
                .header(AuthTransport.TOKEN_HEADER, otherToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("TCKN_REQUIRED"));

        assertThat(tcknRecords(owner)).isEqualTo(1);
        assertThat(tcknRecords(other)).isZero();

        mvc.perform(nativeTckn(otherToken, SECOND_TCKN))
                .andExpect(status().isOk());

        assertThat(tcknRecords(other)).isEqualTo(1);
    }

    @Test
    void inactiveAccountRetainsTcknAcrossHttpRequests()
            throws Exception {

        String owner = registered();
        String other = registered();

        String ownerToken = nativeLogin(owner);
        String otherToken = nativeLogin(other);

        mvc.perform(nativeTckn(ownerToken, FIRST_TCKN))
                .andExpect(status().isOk());

        jdbc.update("""
                UPDATE user_account
                SET account_status = 'INACTIVE',
                    deactivated_at = UTC_TIMESTAMP(6)
                WHERE email = ?
                """, owner);

        mvc.perform(nativeTckn(ownerToken, SECOND_TCKN))
                .andExpect(status().isUnauthorized());

        mvc.perform(nativeTckn(otherToken, FIRST_TCKN))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code")
                        .value("TCKN_REGISTRATION_CONFLICT"));

        assertThat(tcknRecords(owner)).isEqualTo(1);
        assertThat(tcknRecords(other)).isZero();
    }

    @Test
    void repeatedHttpRegistrationNeverReplacesProtectedRecord()
            throws Exception {

        String email = registered();
        String token = nativeLogin(email);

        mvc.perform(nativeTckn(token, FIRST_TCKN))
                .andExpect(status().isOk());

        long id = accountId(email);

        byte[] ciphertextBefore = jdbc.queryForObject("""
                SELECT tckn_encrypted FROM patient_tckn
                WHERE account_id = ?
                """, byte[].class, id);

        byte[] nonceBefore = jdbc.queryForObject("""
                SELECT encryption_nonce FROM patient_tckn
                WHERE account_id = ?
                """, byte[].class, id);

        LocalDateTime registeredBefore = jdbc.queryForObject("""
                SELECT registered_at FROM patient_tckn
                WHERE account_id = ?
                """, LocalDateTime.class, id);

        mvc.perform(nativeTckn(token, FIRST_TCKN))
                .andExpect(status().isOk());

        mvc.perform(nativeTckn(token, SECOND_TCKN))
                .andExpect(status().isConflict());

        assertThat(jdbc.queryForObject("""
                SELECT tckn_encrypted FROM patient_tckn
                WHERE account_id = ?
                """, byte[].class, id))
                .containsExactly(ciphertextBefore);

        assertThat(jdbc.queryForObject("""
                SELECT encryption_nonce FROM patient_tckn
                WHERE account_id = ?
                """, byte[].class, id))
                .containsExactly(nonceBefore);

        assertThat(jdbc.queryForObject("""
                SELECT registered_at FROM patient_tckn
                WHERE account_id = ?
                """, LocalDateTime.class, id))
                .isEqualTo(registeredBefore);

        assertThat(tcknRecords(email)).isEqualTo(1);
        assertThat(tcknAttempts(email)).isEqualTo(3);
    }

    @Test
    void tcknRateLimitIsSharedAcrossWebAndNativeSessions()
            throws Exception {

        String email = registered();

        String token = nativeLogin(email);

        WebSession web = csrf(webLogin(email));

        for (int i = 0; i < 3; i++) {
            mvc.perform(nativeTckn(token, "invalid-test-input"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code")
                            .value("INVALID_TCKN"));
        }

        for (int i = 0; i < 2; i++) {
            mvc.perform(webJson(
                    put(AuthEndpoints.TCKN),
                    web,
                    tcknBody("invalid-test-input")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code")
                            .value("INVALID_TCKN"));
        }

        String retryAfter = mvc.perform(
                nativeTckn(token, FIRST_TCKN))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code")
                        .value("RATE_LIMITED"))
                .andReturn().getResponse()
                .getHeader(HttpHeaders.RETRY_AFTER);

        assertThat(retryAfter).isNotBlank();

        assertThat(Long.parseLong(retryAfter))
                .isBetween(1L, 900L);

        // Logging in again cannot reset the TCKN limiter.

        String freshToken = nativeLogin(email);

        mvc.perform(nativeTckn(freshToken, FIRST_TCKN))
                .andExpect(status().isTooManyRequests());

        assertThat(tcknRecords(email)).isZero();
        assertThat(tcknAttempts(email)).isEqualTo(5);
    }

    @Test
    void tcknRegistrationDoesNotRenewIdleDeadline()
            throws Exception {

        String email = registered();
        String token = nativeLogin(email);

        Instant previousActivity = setLastActivity(
                token, Duration.ofMinutes(10));

        mvc.perform(nativeTckn(token, FIRST_TCKN))
                .andExpect(status().isOk());

        assertThat(activityOf(token))
                .isEqualTo(previousActivity);

        mvc.perform(get(AuthEndpoints.ME)
                .header(AuthTransport.TOKEN_HEADER, token))
                .andExpect(status().isOk());

        assertThat(activityOf(token))
                .isEqualTo(previousActivity);
    }

    @Test
    void tcknNeverAppearsInResponsesOrApplicationLogs(
            CapturedOutput output) throws Exception {

        String first = registered();
        String other = registered();

        String firstToken = nativeLogin(first);
        String otherToken = nativeLogin(other);

        String success = mvc.perform(
                nativeTckn(firstToken, FIRST_TCKN))
                .andExpect(status().isOk())
                .andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        String conflict = mvc.perform(
                nativeTckn(otherToken, FIRST_TCKN))
                .andExpect(status().isConflict())
                .andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        String malformed = mvc.perform(nativeJson(
                put(AuthEndpoints.TCKN),
                "{\"tckn\":\"" + SECOND_TCKN + "\"")
                .header(AuthTransport.TOKEN_HEADER, otherToken))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        assertThat(success + conflict + malformed)
                .doesNotContain(FIRST_TCKN)
                .doesNotContain(SECOND_TCKN)
                .doesNotContain(firstToken)
                .doesNotContain(otherToken);

        assertThat(output.getAll())
                .doesNotContain(FIRST_TCKN)
                .doesNotContain(SECOND_TCKN)
                .doesNotContain(firstToken)
                .doesNotContain(otherToken);

        assertThat(tcknRecords(first)).isEqualTo(1);
        assertThat(tcknRecords(other)).isZero();
    }

    @Test
    void registeredProfileSurvivesReloginAndRejectsInvalidAndForeignWrites() throws Exception {
        String email = registered();
        String owner = nativeLogin(email);
        String other = nativeLogin(registered());
        String profile = "/api/v1/profile";
        String personal = profile + "/demographics";
        String body = """
                {"birthDate":"2000-02-29","sex":"FEMALE","pregnant":false,"breastfeeding":null}
                """;
        mvc.perform(nativeJson(put(personal), body).header(AuthTransport.TOKEN_HEADER, owner)
                        .header(HttpHeaders.IF_MATCH, "\"0\""))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("TCKN_REQUIRED"));
        assertThat(count("SELECT COUNT(*) FROM patient_health_profile p JOIN user_account u ON u.account_id=p.account_id WHERE u.email=?", email))
                .isZero();
        mvc.perform(nativeTckn(owner, FIRST_TCKN)).andExpect(status().isOk());
        mvc.perform(nativeTckn(other, SECOND_TCKN)).andExpect(status().isOk());
        String ingredient = "scrum133-" + UUID.randomUUID();
        syntheticIngredients.add(ingredient);
        jdbc.update("INSERT INTO active_ingredient(standard_name,name_tr) VALUES (?,?)", ingredient, ingredient);
        long ingredientId = jdbc.queryForObject(
                "SELECT ingredient_id FROM active_ingredient WHERE standard_name=?", Long.class, ingredient);
        String active = profile + "/allergies/active";
        String allergyBody = "{\"type\":\"ACTIVE\",\"activeIngredientId\":" + ingredientId + "}";
        var added = mvc.perform(nativeJson(post(active), allergyBody)
                        .header(AuthTransport.TOKEN_HEADER, owner).header(HttpHeaders.IF_MATCH, "\"0\""))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String allergyId = com.jayway.jsonpath.JsonPath.read(added.getContentAsString(), "$.items[0].entryId");
        mvc.perform(delete(active + "/" + allergyId).header(AuthTransport.TOKEN_HEADER, other)
                        .header(HttpHeaders.IF_MATCH, "\"0\"").header("X-Entry-Version", "1"))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(nativeJson(put(profile + "/conditions/status"), "{\"status\":\"NONE_REPORTED\"}")
                        .header(AuthTransport.TOKEN_HEADER, owner).header(HttpHeaders.IF_MATCH, "\"0\""))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NONE_REPORTED"));
        mvc.perform(nativeJson(put(personal), body).header(AuthTransport.TOKEN_HEADER, owner)
                        .header(HttpHeaders.IF_MATCH, "\"0\""))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.ETAG, "\"1\""));
        mvc.perform(nativeJson(put(personal), body.replace("2000", "2001")).header(AuthTransport.TOKEN_HEADER, owner)
                        .header(HttpHeaders.IF_MATCH, "\"1\""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BIRTH_DATE_INVALID"));
        mvc.perform(get(profile).header(AuthTransport.TOKEN_HEADER, other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.demographics.version").value(0))
                .andExpect(jsonPath("$.conditions.status").value("NOT_RECORDED"))
                .andExpect(jsonPath("$.demographics.birthDate").isEmpty());
        mvc.perform(nativeJson(put(personal), body).header(AuthTransport.TOKEN_HEADER, other)
                        .header(HttpHeaders.IF_MATCH, "\"1\""))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(post(AuthEndpoints.LOGOUT).header(AuthTransport.TOKEN_HEADER, owner))
                .andExpect(status().isNoContent());
        String reloggedOwner = nativeLogin(email);
        mvc.perform(get(profile).header(AuthTransport.TOKEN_HEADER, reloggedOwner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.demographics.version").value(1))
                .andExpect(jsonPath("$.conditions.status").value("NONE_REPORTED"))
                .andExpect(jsonPath("$.conditions.version").value(1))
                .andExpect(jsonPath("$.demographics.birthDate").value("2000-02-29"))
                .andExpect(jsonPath("$.demographics.age").isNumber())
                .andExpect(jsonPath("$.demographics.sex").value("FEMALE"))
                .andExpect(jsonPath("$.demographics.pregnant").value(false))
                .andExpect(jsonPath("$.demographics.breastfeeding").isEmpty());
        mvc.perform(get(active).header(AuthTransport.TOKEN_HEADER, reloggedOwner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].activeIngredientId").value(ingredientId));
        mvc.perform(delete(active + "/" + allergyId).header(AuthTransport.TOKEN_HEADER, reloggedOwner)
                        .header(HttpHeaders.IF_MATCH, "\"1\"").header("X-Entry-Version", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(post(AuthEndpoints.LOGOUT).header(AuthTransport.TOKEN_HEADER, reloggedOwner))
                .andExpect(status().isNoContent());
        mvc.perform(get(active).header(AuthTransport.TOKEN_HEADER, nativeLogin(email)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NOT_RECORDED"))
                .andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(nativeJson(put(personal), body.replace("FEMALE", "OTHER")).header(AuthTransport.TOKEN_HEADER, other)
                        .header(HttpHeaders.IF_MATCH, "\"0\""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.field").value("sex"));
        mvc.perform(get(profile).header(AuthTransport.TOKEN_HEADER, other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.demographics.version").value(0))
                .andExpect(jsonPath("$.demographics.sex").isEmpty());
    }


    @Test
    void allProfileSectionsSurviveRealSessionsAndEntryRemoval() throws Exception {
        String email = registered();
        String owner = nativeLogin(email);
        String other = nativeLogin(registered());
        mvc.perform(nativeTckn(owner, FIRST_TCKN)).andExpect(status().isOk());
        mvc.perform(nativeTckn(other, SECOND_TCKN)).andExpect(status().isOk());

        // Synthetic catalog adapter for persistence only. Live WHO remains a separate check.
        long conditionId = 1234;
        var condition = new ConditionCatalog.Category(conditionId, ConditionCatalog.MMS, ConditionCatalog.RELEASE,
                ConditionCatalog.LANGUAGE, "1A00", "category", true, true, true, "Synthetic condition");
        org.mockito.Mockito.when(conditions.find(conditionId, ConditionCatalog.RELEASE, ConditionCatalog.LANGUAGE))
                .thenReturn(Optional.of(condition));
        String label = "pa-" + UUID.randomUUID().toString().substring(0, 10);
        long ingredient = insertCatalogRow("active_ingredient", "ingredient_id",
                "INSERT INTO active_ingredient(standard_name,name_tr) VALUES (?,?)", label, label);
        long dataset = insertCatalogRow("dataset_version", "dataset_version_id",
                "INSERT INTO dataset_version(version_label) VALUES (?)", label);
        long excipient = insertCatalogRow("excipient", "excipient_id",
                "INSERT INTO excipient(standard_name,name_tr,dataset_version_id) VALUES (?,?,?)", label, label, dataset);
        long form = insertCatalogRow("pharmaceutical_form", "form_id",
                "INSERT INTO pharmaceutical_form(code,name_tr) VALUES (?,?)", label, label);
        long unit = insertCatalogRow("unit", "unit_id",
                "INSERT INTO unit(code,dimension,factor_to_base) VALUES (?,'MASS',1)", label);
        long source = insertCatalogRow("source_document", "source_id", """
                INSERT INTO source_document(document_type,title,url,document_version_date,access_date,last_review_date,file_sha256)
                VALUES ('SMPC_KUB','Synthetic',?,'2026-01-01','2026-01-02','2026-01-03',?)
                """, "https://example.invalid/" + label, "0".repeat(64));
        long medication = insertCatalogRow("medication_product", "medication_id", """
                INSERT INTO medication_product(product_name,form_id,is_combination,primary_source_id,dataset_version_id,
                    validation_status,last_review_date) VALUES (?,?,0,?,?,'VERIFIED','2026-01-03')
                """, label, form, source, dataset);
        jdbc.update("INSERT INTO medication_source(medication_id,source_id) VALUES (?,?)", medication, source);
        catalogCleanup.add(() -> jdbc.update("DELETE FROM medication_source WHERE medication_id=?", medication));
        jdbc.update("""
                INSERT INTO validation_record(medication_id,reviewer,review_date,outcome,checked_fields,dataset_version_id)
                VALUES (?, 'Synthetic', '2026-01-03', 'APPROVED', JSON_ARRAY('record'), ?)
                """, medication, dataset);
        catalogCleanup.add(() -> jdbc.update("DELETE FROM validation_record WHERE medication_id=?", medication));

        String base = "/api/v1/profile";
        mvc.perform(nativeJson(put(base + "/demographics"),
                        "{\"birthDate\":\"2000-02-29\",\"sex\":\"FEMALE\",\"pregnant\":true,\"breastfeeding\":false}")
                        .header(AuthTransport.TOKEN_HEADER, owner).header(HttpHeaders.IF_MATCH, "\"0\""))
                .andExpect(status().isOk());
        String dose = """
                {"doseValue":0.125,"doseUnitId":%d,"frequencyType":"REGULAR","doseCount":1,
                 "intervalValue":2,"intervalUnit":"DAY"}
                """.formatted(unit);
        var fixtures = List.of(
                new ProfileEntryFixture("/conditions", "{\"conditionId\":" + conditionId + "}", "conditionId", conditionId),
                new ProfileEntryFixture("/allergies/active",
                        "{\"type\":\"ACTIVE\",\"activeIngredientId\":" + ingredient + "}", "activeIngredientId", ingredient),
                new ProfileEntryFixture("/allergies/excipient",
                        "{\"type\":\"EXCIPIENT\",\"excipientId\":" + excipient + "}", "excipientId", excipient),
                new ProfileEntryFixture("/medications", "{\"medicationId\":" + medication + "," + dose.substring(1),
                        "medicationId", medication));
        var entries = new ArrayList<String>();
        for (var fixture : fixtures) {
            String path = base + fixture.path();
            var created = mvc.perform(nativeJson(post(path), fixture.body())
                            .header(AuthTransport.TOKEN_HEADER, owner).header(HttpHeaders.IF_MATCH, "\"0\""))
                    .andExpect(status().isCreated()).andReturn().getResponse();
            String id = com.jayway.jsonpath.JsonPath.read(created.getContentAsString(), "$.items[0].entryId");
            entries.add(id);
            mvc.perform(get(path).header(AuthTransport.TOKEN_HEADER, other))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
            mvc.perform(delete(path + "/" + id).header(AuthTransport.TOKEN_HEADER, other)
                            .header(HttpHeaders.IF_MATCH, "\"0\"").header("X-Entry-Version", "1"))
                    .andExpect(status().isPreconditionFailed());
        }
        String regimen = base + "/medications/" + entries.getLast();
        mvc.perform(nativeJson(put(regimen), dose.replace("0.125", "0.5"))
                        .header(AuthTransport.TOKEN_HEADER, owner).header(HttpHeaders.IF_MATCH, "\"1\"")
                        .header("X-Entry-Version", "1"))
                .andExpect(status().isOk());
        mvc.perform(nativeJson(put(regimen), dose.replace("0.125", "0.0001"))
                        .header(AuthTransport.TOKEN_HEADER, owner).header(HttpHeaders.IF_MATCH, "\"2\"")
                        .header("X-Entry-Version", "2"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(AuthEndpoints.LOGOUT).header(AuthTransport.TOKEN_HEADER, owner))
                .andExpect(status().isNoContent());

        String reloaded = nativeLogin(email);
        mvc.perform(get(base).header(AuthTransport.TOKEN_HEADER, reloaded))
                .andExpect(status().isOk()).andExpect(jsonPath("$.demographics.birthDate").value("2000-02-29"))
                .andExpect(jsonPath("$.demographics.age").isNumber()).andExpect(jsonPath("$.demographics.sex").value("FEMALE"))
                .andExpect(jsonPath("$.demographics.pregnant").value(true))
                .andExpect(jsonPath("$.demographics.breastfeeding").value(false))
                .andExpect(jsonPath("$.medications.items[0].doseValue").value(0.5))
                .andExpect(jsonPath("$.medications.items[0].doseUnitId").value(unit))
                .andExpect(jsonPath("$.medications.items[0].doseCount").value(1))
                .andExpect(jsonPath("$.medications.items[0].intervalValue").value(2))
                .andExpect(jsonPath("$.medications.items[0].intervalUnit").value("DAY"))
                .andExpect(jsonPath("$.medications.items[0].frequencyType").value("REGULAR"));
        for (int i = 0; i < fixtures.size(); i++) {
            var fixture = fixtures.get(i);
            String path = base + fixture.path();
            String revision = fixture.path().equals("/medications") ? "2" : "1";
            mvc.perform(get(path).header(AuthTransport.TOKEN_HEADER, reloaded))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items[0]." + fixture.idField()).value(fixture.catalogId()));
            mvc.perform(delete(path + "/" + entries.get(i)).header(AuthTransport.TOKEN_HEADER, reloaded)
                            .header(HttpHeaders.IF_MATCH, "\"" + revision + "\"").header("X-Entry-Version", revision))
                    .andExpect(status().isOk());
        }
        mvc.perform(post(AuthEndpoints.LOGOUT).header(AuthTransport.TOKEN_HEADER, reloaded))
                .andExpect(status().isNoContent());
        String afterRemoval = nativeLogin(email);
        for (var fixture : fixtures) {
            mvc.perform(get(base + fixture.path()).header(AuthTransport.TOKEN_HEADER, afterRemoval))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NOT_RECORDED"))
                    .andExpect(jsonPath("$.items").isEmpty());
        }
    }

    // ---- SCRUM-134 active ingredient allergy assessment over the real chain ----

    /**
     * Real sessions, TCKN gate, encrypted profile and catalog rules together. Synthetic combination product;
     * a technical regression, not a SCRUM-144 reference case.
     */
    @Test
    void activeAllergyAssessmentUsesTheSessionPatientsProfileOverNativeAndWeb() throws Exception {
        String email = registered();
        String owner = nativeLogin(email);
        String other = nativeLogin(registered());
        mvc.perform(nativeTckn(owner, FIRST_TCKN)).andExpect(status().isOk());
        mvc.perform(nativeTckn(other, SECOND_TCKN)).andExpect(status().isOk());

        String label = "pa134-" + UUID.randomUUID().toString().substring(0, 10);
        long first = insertCatalogRow("active_ingredient", "ingredient_id",
                "INSERT INTO active_ingredient(standard_name,name_tr) VALUES (?,?)", label + "-a", label + "-a");
        long second = insertCatalogRow("active_ingredient", "ingredient_id",
                "INSERT INTO active_ingredient(standard_name,name_tr) VALUES (?,?)", label + "-b", label + "-b");
        jdbc.update("UPDATE active_ingredient SET moiety_ingredient_id=ingredient_id WHERE ingredient_id IN (?,?)", first, second);
        catalogCleanup.add(() -> jdbc.update(
                "UPDATE active_ingredient SET moiety_ingredient_id=NULL WHERE ingredient_id IN (?,?)", first, second));
        long dataset = insertCatalogRow("dataset_version", "dataset_version_id",
                "INSERT INTO dataset_version(version_label) VALUES (?)", label);
        long form = insertCatalogRow("pharmaceutical_form", "form_id",
                "INSERT INTO pharmaceutical_form(code,name_tr) VALUES (?,?)", label, label);
        long unit = insertCatalogRow("unit", "unit_id",
                "INSERT INTO unit(code,dimension,factor_to_base) VALUES (?,'MASS',1)", label);
        long source = insertCatalogRow("source_document", "source_id", """
                INSERT INTO source_document(document_type,title,url,document_version_date,access_date,last_review_date,file_sha256)
                VALUES ('SMPC_KUB','Synthetic',?,'2026-01-01','2026-01-02','2026-01-03',?)
                """, "https://example.invalid/" + label, "0".repeat(64));
        long medication = insertCatalogRow("medication_product", "medication_id", """
                INSERT INTO medication_product(product_name,form_id,is_combination,primary_source_id,dataset_version_id,
                    validation_status,last_review_date) VALUES (?,?,1,?,?,'VERIFIED','2026-01-03')
                """, label, form, source, dataset);
        jdbc.update("INSERT INTO medication_source(medication_id,source_id) VALUES (?,?)", medication, source);
        catalogCleanup.add(() -> jdbc.update("DELETE FROM medication_source WHERE medication_id=?", medication));
        for (long ingredient : List.of(first, second)) {
            jdbc.update("""
                    INSERT INTO medication_active_ingredient(medication_id, ingredient_id, strength_value, strength_unit_id,
                      concentration_basis, strength_text_source, normalized_strength, source_id, source_section,
                      verification_status, dataset_version_id)
                    VALUES (?, ?, 1, ?, 'PER_UNIT_DOSE', '1 mg', 1, ?, '2', 'VERIFIED', ?)
                    """, medication, ingredient, unit, source, dataset);
        }
        catalogCleanup.add(() -> jdbc.update("DELETE FROM medication_active_ingredient WHERE medication_id=?", medication));
        jdbc.update("""
                INSERT INTO validation_record(medication_id,reviewer,review_date,outcome,checked_fields,dataset_version_id)
                VALUES (?, 'Synthetic', '2026-01-03', 'APPROVED', JSON_ARRAY('record','active_ingredients'), ?)
                """, medication, dataset);
        catalogCleanup.add(() -> jdbc.update("DELETE FROM validation_record WHERE medication_id=?", medication));

        mvc.perform(nativeJson(post("/api/v1/profile/allergies/active"),
                        "{\"type\":\"ACTIVE\",\"activeIngredientId\":" + second + "}")
                        .header(AuthTransport.TOKEN_HEADER, owner).header(HttpHeaders.IF_MATCH, "\"0\""))
                .andExpect(status().isCreated());

        String path = ProfileEndpoints.ACTIVE_ALLERGY_ASSESSMENT;
        String body = "{\"medicationId\":\"" + medication + "\",\"confirmed\":true}";
        // Native: token only, no CSRF; the patient is the session's, never the body's.
        mvc.perform(nativeJson(post(path), body).header(AuthTransport.TOKEN_HEADER, owner))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.assessmentStatus").value("COMPLETE"))
                .andExpect(jsonPath("$.medication.id").value(Long.toString(medication)))
                .andExpect(jsonPath("$.warnings.length()").value(1))
                .andExpect(jsonPath("$.warnings[0].componentIngredientId").value(Long.toString(second)))
                .andExpect(jsonPath("$.warnings[0].source.sourceId").value(Long.toString(source)))
                .andExpect(jsonPath("$.checkedScope.checkedComponents.length()").value(2))
                .andExpect(jsonPath("$.noMatch").isEmpty())
                .andExpect(jsonPath("$.notice.code").value("INFORMATIONAL_USE_ONLY"))
                .andExpect(jsonPath("$.notice.approved").value(false));
        // The other patient is assessed on their own, empty, profile.
        mvc.perform(nativeJson(post(path), body).header(AuthTransport.TOKEN_HEADER, other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.warnings").isEmpty())
                .andExpect(jsonPath("$.unavailableChecks[0].code").value("ALLERGY_LIST_NOT_RECORDED"));
        mvc.perform(nativeJson(post(path), body).header(AuthTransport.TOKEN_HEADER, owner)
                        .cookie(new Cookie(AuthTransport.SESSION_COOKIE, "x")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MIXED_AUTH_TRANSPORT"));
        mvc.perform(nativeJson(post(path), body))
                .andExpect(status().isUnauthorized());

        // Web: session cookie plus CSRF header; without the header the request is refused first.
        WebSession web = csrf(webLogin(email));
        mvc.perform(webJson(post(path), web, body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.assessmentStatus").value("COMPLETE"))
                .andExpect(jsonPath("$.warnings[0].componentIngredientId").value(Long.toString(second)));
        mvc.perform(webJson(post(path), web.withoutToken(), body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
    }

    private record ProfileEntryFixture(String path, String body, String idField, long catalogId) {}

    private long insertCatalogRow(String table, String idColumn, String sql, Object... values) {
        var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(sql, new String[]{idColumn});
            for (int i = 0; i < values.length; i++) {
                statement.setObject(i + 1, values[i]);
            }
            return statement;
        }, key);
        long id = java.util.Objects.requireNonNull(key.getKey()).longValue();
        catalogCleanup.add(() -> jdbc.update("DELETE FROM " + table + " WHERE " + idColumn + "=?", id));
        return id;
    }

    private static String tcknBody(String identifier) {
        return "{\"tckn\":\"" + identifier + "\"}";
    }

    private MockHttpServletRequestBuilder nativeTckn(
            String token, String identifier) {

        return nativeJson(
                put(AuthEndpoints.TCKN),
                tcknBody(identifier))
                .header(AuthTransport.TOKEN_HEADER, token);
    }

    private int tcknRecords(String email) {
        return count("""
                SELECT COUNT(*) FROM patient_tckn t
                JOIN user_account u ON u.account_id = t.account_id
                WHERE u.email = ?
                """, email);
    }

    private int tcknAttempts(String email) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(r.attempt_count), 0)
                FROM tckn_rate_limit r
                JOIN user_account u ON u.account_id = r.account_id
                WHERE u.email = ?
                """, Integer.class, email);
    }

	// ---- Helpers ----

	private record WebSession(Cookie cookie, String sessionId, String headerName, String token) {

		static WebSession from(String setCookie, WebSession previous) {
			String value = setCookie.substring(setCookie.indexOf('=') + 1, setCookie.indexOf(';'));
			String sessionId = new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
			return new WebSession(new Cookie(AuthTransport.SESSION_COOKIE, value), sessionId,
					previous == null ? null : previous.headerName(), previous == null ? null : previous.token());
		}

		WebSession withoutToken() {
			return new WebSession(cookie, sessionId, null, null);
		}
	}

	/** GET /csrf; creates an anonymous session when there is none. */
	private WebSession csrf(WebSession current) throws Exception {
		MockHttpServletRequestBuilder request = get(AuthEndpoints.CSRF).with(remote());
		if (current != null) {
			request.cookie(current.cookie());
		}
		MockHttpServletResponse response = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();
		String body = response.getContentAsString(StandardCharsets.UTF_8);
		String headerName = com.jayway.jsonpath.JsonPath.read(body, "$.headerName");
		String token = com.jayway.jsonpath.JsonPath.read(body, "$.token");
		String setCookie = response.getHeader(HttpHeaders.SET_COOKIE);
		if (setCookie == null) {
			return new WebSession(current.cookie(), current.sessionId(), headerName, token);
		}
		WebSession created = WebSession.from(setCookie, null);
		return new WebSession(created.cookie(), created.sessionId(), headerName, token);
	}

	private WebSession webLogin(String email) throws Exception {
		WebSession anonymous = csrf(null);
		String setCookie = mvc.perform(webJson(post(AuthEndpoints.LOGIN), anonymous, loginBody(email, PASSWORD)))
				.andExpect(status().isOk()).andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
		return WebSession.from(setCookie, null);
	}

	private String nativeLogin(String email) throws Exception {
		return mvc.perform(nativeJson(post(AuthEndpoints.LOGIN), loginBody(email, PASSWORD)))
				.andExpect(status().isOk()).andReturn().getResponse().getHeader(AuthTransport.TOKEN_HEADER);
	}

	private org.springframework.test.web.servlet.ResultActions login(String email, String password) throws Exception {
		return mvc.perform(nativeJson(post(AuthEndpoints.LOGIN), loginBody(email, password)));
	}

	private String loginFailureBody(String email, String password) throws Exception {
		return login(email, password).andExpect(status().isUnauthorized()).andReturn().getResponse()
				.getContentAsString(StandardCharsets.UTF_8);
	}

	private org.springframework.test.web.servlet.ResultActions register(String fullName, String email, String password)
			throws Exception {
		emails.add(AccountInput.normalizeEmail(email));
		return mvc.perform(nativeJson(post(AuthEndpoints.REGISTER), """
				{"fullName":"%s","email":"%s","password":"%s"}""".formatted(fullName, email, password)));
	}

	private String registered() throws Exception {
		String email = email();
		// Registrations use their own IP, so they do not count against the IP under test.
		String testIp = ip;
		ip = "10.253." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(1, 255);
		try {
			register("Test User", email, PASSWORD).andExpect(status().isCreated());
		}
		finally {
			ip = testIp;
		}
		return email;
	}

	private String email() {
		String email = "auth-" + UUID.randomUUID() + "@example.com";
		emails.add(email);
		return email;
	}

	private static String loginBody(String email, String password) {
		return """
				{"email":"%s","password":"%s"}""".formatted(email, password);
	}

	private MockHttpServletRequestBuilder nativeJson(MockHttpServletRequestBuilder request, String body) {
		return request.header(AuthTransport.TRANSPORT_HEADER, AuthTransport.NATIVE_TRANSPORT)
				.contentType(MediaType.APPLICATION_JSON).characterEncoding("UTF-8").content(body).with(remote());
	}

	private MockHttpServletRequestBuilder webJson(MockHttpServletRequestBuilder request, WebSession session,
			String body) {
		request.contentType(MediaType.APPLICATION_JSON).characterEncoding("UTF-8").content(body).with(remote());
		if (session != null) {
			request.cookie(session.cookie());
			if (session.token() != null) {
				request.header(session.headerName(), session.token());
			}
		}
		return request;
	}

	private org.springframework.test.web.servlet.request.RequestPostProcessor remote() {
		String address = ip;
		return request -> {
			request.setRemoteAddr(address);
			return request;
		};
	}

	private Instant setLastActivity(String sessionId, Duration idle) {
		Instant value = AuthTime.micros(Instant.now().minus(idle));
		int updated = jdbc.update("""
				UPDATE auth_session_activity a JOIN spring_session s ON s.primary_id = a.session_primary_id
				SET a.last_activity_at = ? WHERE s.session_id = ?
				""", AuthTime.toDb(value), sessionId);
		assertThat(updated).isEqualTo(1);
		return value;
	}

	private Instant activityOf(String sessionId) {
		return jdbc.query("""
				SELECT a.last_activity_at FROM auth_session_activity a
				JOIN spring_session s ON s.primary_id = a.session_primary_id WHERE s.session_id = ?
				""", (row, index) -> AuthTime.fromDb(row.getObject(1, LocalDateTime.class)), sessionId)
				.stream().findFirst().orElse(null);
	}

	private boolean sessionExists(String sessionId) {
		return count("SELECT COUNT(*) FROM spring_session WHERE session_id = ?", sessionId) == 1;
	}

	private long anonymousSessions() {
		return jdbc.queryForObject("SELECT COUNT(*) FROM spring_session WHERE principal_name IS NULL", Long.class);
	}

	private int anonymousSessionAttempts() {
		return jdbc.query("SELECT attempt_count FROM auth_rate_limit WHERE limit_scope = 'ANONYMOUS_SESSION_IP'",
				(row, index) -> row.getInt(1)).stream().mapToInt(Integer::intValue).sum();
	}

	private boolean csrfTokenStored(String sessionId) {
		return count("""
				SELECT COUNT(*) FROM spring_session_attributes a JOIN spring_session s ON s.primary_id = a.session_primary_id
				WHERE s.session_id = ? AND a.attribute_name LIKE '%HttpSessionCsrfTokenRepository.CSRF_TOKEN'
				""", sessionId) == 1;
	}

	private long accountId(String email) {
		return jdbc.queryForObject("SELECT account_id FROM user_account WHERE email = ?", Long.class, email);
	}

	private String hashOf(String email) {
		return jdbc.queryForObject("SELECT password_hash FROM user_account WHERE email = ?", String.class, email);
	}

	private int count(String sql, Object argument) {
		return jdbc.queryForObject(sql, Integer.class, argument);
	}
}
