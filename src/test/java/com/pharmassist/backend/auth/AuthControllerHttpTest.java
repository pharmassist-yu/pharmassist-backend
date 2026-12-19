package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.HttpMediaTypeNotSupportedException;

import com.pharmassist.backend.auth.AuthSessionRepository.SessionAccount;
import com.pharmassist.backend.auth.UserAccountRepository.Account;

/**
 * SCRUM-132 HTTP and security contract with the services mocked: deny by default, CSRF for web mutations,
 * native transport, mixed-transport rejection, input validation and error bodies. No database is needed.
 */
@WebMvcTest(AuthController.class)
@Import({ AuthSecurityTestSupport.class, ClientAddress.class, com.pharmassist.backend.config.CorsConfig.class })
class AuthControllerHttpTest {

	private static final String REGISTRATION = """
			{"fullName":"Test User","email":"patient@example.com","password":"mavi bisiklet ve kırmızı kapı"}""";
	private static final String LOGIN = """
			{"email":"patient@example.com","password":"mavi bisiklet ve kırmızı kapı"}""";

	@Autowired
	MockMvc mvc;

	@MockitoBean
	AuthService authService;

	@MockitoBean
	AuthSessionService sessionService;

	@MockitoBean
	TcknService tcknService;

	/** The session lookup mock from {@link AuthSecurityTestSupport}; shared, so tests that stub it reset it. */
	@Autowired
	AuthSessionRepository sessions;

	private static final String WEB_ORIGIN = "http://localhost:8081";

	@Test
	void mePreflightAllowsCredentialsForConfiguredOrigin() throws Exception {
		mvc.perform(options(AuthEndpoints.ME)
				.header(HttpHeaders.ORIGIN, WEB_ORIGIN)
				.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
			.andExpect(status().is2xxSuccessful())
			.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, WEB_ORIGIN))
			.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
	}

	@Test
	void anonymousMeRetainsCorsHeadersOnUnauthorizedResponse() throws Exception {
		mvc.perform(get(AuthEndpoints.ME)
				.header(HttpHeaders.ORIGIN, WEB_ORIGIN))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
			.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, WEB_ORIGIN))
			.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
	}

	@Test
	void untrustedOriginCannotReadMe() throws Exception {
		mvc.perform(get(AuthEndpoints.ME)
				.header(HttpHeaders.ORIGIN, "https://untrusted.invalid"))
			.andExpect(status().isForbidden())
			.andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
			.andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS));
	}

	@Test
	void webRegistrationWithCsrfCreatesAPatientAndNoSession() throws Exception {
		mvc.perform(json(post(AuthEndpoints.REGISTER), REGISTRATION).with(csrf()))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.message").value(AuthController.REGISTERED_MESSAGE))
				.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
				.andExpect(header().doesNotExist(AuthTransport.TOKEN_HEADER))
				.andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
		verify(authService).register(any(), anyString());
		verifyNoInteractions(sessionService);
	}

	@Test
	void webMutationsWithoutCsrfAreRejectedBeforeTheController() throws Exception {
		mvc.perform(json(post(AuthEndpoints.REGISTER), REGISTRATION)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("CSRF_INVALID"));
		mvc.perform(json(post(AuthEndpoints.LOGIN), LOGIN)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("CSRF_INVALID"));
		mvc.perform(json(post(AuthEndpoints.LOGIN), LOGIN).with(csrf().useInvalidToken()))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
		mvc.perform(post(AuthEndpoints.LOGOUT)).andExpect(status().isForbidden());
		mvc.perform(post(AuthEndpoints.ACTIVITY)).andExpect(status().isForbidden());
		verifyNoInteractions(authService, sessionService);
	}

	@Test
	void nativeRequestsUseTheTransportHeaderInsteadOfCsrf() throws Exception {
		when(authService.authenticate(any(), anyString()))
				.thenReturn(new Account(7, "patient@example.com", "Test User", "$argon2id$x", "PATIENT", true));
		mvc.perform(json(post(AuthEndpoints.LOGIN), LOGIN).header(AuthTransport.TRANSPORT_HEADER, "native"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.userId").value("7"))
				.andExpect(jsonPath("$.fullName").value("Test User"))
				.andExpect(jsonPath("$.role").value("PATIENT"))
				.andExpect(jsonPath("$.tcknRegistered").value(false))
				.andExpect(jsonPath("$.email").doesNotExist())
				.andExpect(jsonPath("$.passwordHash").doesNotExist());
		mvc.perform(json(post(AuthEndpoints.REGISTER), REGISTRATION).header(AuthTransport.TRANSPORT_HEADER, "native"))
				.andExpect(status().isCreated());
	}

	@Test
	void aCookieTogetherWithANativeHeaderIsRejected() throws Exception {
		Cookie cookie = new Cookie(AuthTransport.SESSION_COOKIE, "c2Vzc2lvbg");
		mvc.perform(json(post(AuthEndpoints.LOGIN), LOGIN).header(AuthTransport.TRANSPORT_HEADER, "native").cookie(cookie))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MIXED_AUTH_TRANSPORT"));
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, "token").cookie(cookie))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MIXED_AUTH_TRANSPORT"));
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TRANSPORT_HEADER, "browser"))
				.andExpect(status().isBadRequest());
		verifyNoInteractions(authService, sessionService);
	}

	@Test
	void protectedEndpointsRequireASession() throws Exception {
		mvc.perform(get(AuthEndpoints.ME)).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
				.andExpect(header().string(HttpHeaders.CONTENT_TYPE, containsString("application/json")));
		mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, "unknown-session"))
				.andExpect(status().isUnauthorized());
		mvc.perform(post(AuthEndpoints.LOGOUT).header(AuthTransport.TOKEN_HEADER, "unknown-session"))
				.andExpect(status().isUnauthorized());
		mvc.perform(post(AuthEndpoints.ACTIVITY).header(AuthTransport.TOKEN_HEADER, "unknown-session"))
				.andExpect(status().isUnauthorized());
		verifyNoInteractions(sessionService);
	}

	@Test
	void everythingElseIsDeniedByDefault() throws Exception {
		mvc.perform(get("/api/v1/auth/users")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/v1/profile")).andExpect(status().isUnauthorized());
		mvc.perform(get("/actuator/env")).andExpect(status().isUnauthorized());
		mvc.perform(delete(AuthEndpoints.ME).with(csrf())).andExpect(status().isUnauthorized());
		mvc.perform(put(AuthEndpoints.LOGIN).header(AuthTransport.TRANSPORT_HEADER, "native"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void csrfTokenIsAvailableBeforeLogin() throws Exception {
		mvc.perform(get(AuthEndpoints.CSRF)).andExpect(status().isOk())
				.andExpect(jsonPath("$.headerName").value("X-CSRF-TOKEN"))
				.andExpect(jsonPath("$.token").isNotEmpty())
				.andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
		verify(sessionService).ensureWebSession(any(), anyString());
	}

	@Test
	void nativeCsrfRequestsAreRefusedWithoutASession() throws Exception {
		mvc.perform(get(AuthEndpoints.CSRF).header(AuthTransport.TRANSPORT_HEADER, "native"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CSRF_NOT_APPLICABLE"))
				.andExpect(jsonPath("$.token").doesNotExist())
				.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
				.andExpect(header().doesNotExist(AuthTransport.TOKEN_HEADER)).andExpect(noSession());
		mvc.perform(get(AuthEndpoints.CSRF).header(AuthTransport.TOKEN_HEADER, "unknown-session"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CSRF_NOT_APPLICABLE"))
				.andExpect(noSession());
		verifyNoInteractions(sessionService);
	}

	@Test
	void refusedAnonymousSessionsAre429WithRetryGuidanceAndNoToken() throws Exception {
		doThrow(AuthException.rateLimited(900)).when(sessionService).ensureWebSession(any(), anyString());
		mvc.perform(get(AuthEndpoints.CSRF)).andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.code").value("RATE_LIMITED"))
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "900"))
				.andExpect(jsonPath("$.token").doesNotExist()).andExpect(noSession());
	}

	@Test
	void oversizedBodiesAre413BeforeCsrfSessionsAndServices() throws Exception {
		byte[] oversized = AuthRequestBodyLimitFilterTest.jsonOfSize(AuthRequestBodyLimitFilter.MAX_BODY_BYTES + 1);
		mvc.perform(post(AuthEndpoints.LOGIN).contentType(MediaType.APPLICATION_JSON).content(oversized).with(csrf()))
				.andExpect(status().is(413)).andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"))
				.andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
				.andExpect(content("aaaa", false));
		mvc.perform(post(AuthEndpoints.REGISTER).contentType(MediaType.APPLICATION_JSON).content(oversized)
				.header(AuthTransport.TRANSPORT_HEADER, "native")).andExpect(status().is(413));
		mvc.perform(post(AuthEndpoints.REGISTER).contentType(MediaType.APPLICATION_JSON).content(oversized))
				.andExpect(status().is(413)); // No CSRF token: refused for size before any CSRF work.
		mvc.perform(post(AuthEndpoints.LOGOUT).content(oversized)).andExpect(status().is(413));
		mvc.perform(post(AuthEndpoints.ACTIVITY).content(oversized)).andExpect(status().is(413));
		verifyNoInteractions(authService, sessionService);
	}

	@Test
	void bodiesUpToTheLimitKeepTheirNormalBehavior() throws Exception {
		when(authService.authenticate(any(), anyString()))
				.thenReturn(new Account(7, "patient@example.com", "Test User", "$argon2id$x", "PATIENT", true));
		String padded = LOGIN.substring(0, LOGIN.length() - 1);
		int padding = AuthRequestBodyLimitFilter.MAX_BODY_BYTES - padded.getBytes(StandardCharsets.UTF_8).length - 1;
		byte[] boundary = (padded + " ".repeat(padding) + "}").getBytes(StandardCharsets.UTF_8);
		assertThat(boundary).hasSize(AuthRequestBodyLimitFilter.MAX_BODY_BYTES);
		mvc.perform(post(AuthEndpoints.LOGIN).contentType(MediaType.APPLICATION_JSON).content(boundary).with(csrf()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.userId").value("7"));
		// The CSRF check is unchanged for a body within the limit.
		mvc.perform(post(AuthEndpoints.LOGIN).contentType(MediaType.APPLICATION_JSON).content(boundary))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));

		// The largest valid registration, with every character JSON-escaped, stays well inside the limit.
		StringBuilder fullName = new StringBuilder();
		StringBuilder password = new StringBuilder();
		for (int i = 0; i < 128; i++) {
			String escaped = "\\ud83d\\ude%02x".formatted(0x10 + i % 64); // U+1F610 to U+1F64F
			password.append(escaped);
			if (i < 100) {
				fullName.append(escaped);
			}
		}
		String email = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(61);
		byte[] largestValid = ("{\"fullName\":\"" + fullName + "\",\"email\":\"" + email + "\",\"password\":\""
				+ password + "\"}").getBytes(StandardCharsets.UTF_8);
		assertThat(largestValid.length).isGreaterThan(3_000).isLessThan(AuthRequestBodyLimitFilter.MAX_BODY_BYTES);
		mvc.perform(post(AuthEndpoints.REGISTER).contentType(MediaType.APPLICATION_JSON).content(largestValid)
				.with(csrf())).andExpect(status().isCreated());
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "text/plain", "application/xml", "application/x-www-form-urlencoded",
			"application/merge-patch+json" })
	void nonJsonRegisterAndLoginAre415BeforeAnyService(String contentType) throws Exception {
		for (String path : new String[] { AuthEndpoints.REGISTER, AuthEndpoints.LOGIN }) {
			MockHttpServletRequestBuilder nativeRequest = post(path).content(LOGIN)
					.header(AuthTransport.TRANSPORT_HEADER, "native");
			MockHttpServletRequestBuilder webRequest = post(path).content(LOGIN).with(csrf());
			if (!contentType.isEmpty()) {
				nativeRequest.contentType(contentType);
				webRequest.contentType(contentType);
			}
			for (MockHttpServletRequestBuilder request : new MockHttpServletRequestBuilder[] { nativeRequest, webRequest }) {
				mvc.perform(request).andExpect(status().isUnsupportedMediaType())
						.andExpect(header().string(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE))
						.andExpect(result -> assertThat(result.getResolvedException())
								.isInstanceOf(HttpMediaTypeNotSupportedException.class));
			}
		}
		verifyNoInteractions(authService, sessionService);
	}

	@Test
	void sizeAndCsrfChecksRunBefore415() throws Exception {
		mvc.perform(post(AuthEndpoints.LOGIN).contentType(MediaType.TEXT_PLAIN).content(LOGIN))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
		mvc.perform(post(AuthEndpoints.REGISTER).contentType(MediaType.TEXT_PLAIN)
				.content(AuthRequestBodyLimitFilterTest.jsonOfSize(AuthRequestBodyLimitFilter.MAX_BODY_BYTES + 1))
				.header(AuthTransport.TRANSPORT_HEADER, "native"))
				.andExpect(status().is(413)).andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
		mvc.perform(post(AuthEndpoints.REGISTER).contentType("application/json;charset=UTF-8").content(REGISTRATION)
				.header(AuthTransport.TRANSPORT_HEADER, "native")).andExpect(status().isCreated());
		verifyNoInteractions(sessionService);
	}

	@ParameterizedTest
	@ValueSource(strings = { """
			{"fullName":"Test User","email":"a@example.com","password":"mavi bisiklet ve kırmızı kapı","role":"ADMIN"}""",
			"""
			{"fullName":"Test User","email":"a@example.com","password":"mavi bisiklet ve kırmızı kapı","role":"PATIENT"}""",
			"{\"fullName\":\"Test User\",\"email\":\"a@example.com\"}", "{\"fullName\":1,\"email\":\"a@example.com\",\"password\":\"x\"}",
			"{\"fullName\":1.5,\"email\":\"a@example.com\",\"password\":\"x\"}", "[]", "not json", "" })
	void invalidRegistrationBodiesAre400AndReachNoService(String body) throws Exception {
		mvc.perform(json(post(AuthEndpoints.REGISTER), body).with(csrf())).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		verify(authService, never()).register(any(), anyString());
	}

	@Test
	void validationErrorsNameTheFieldWithATurkishMessage() throws Exception {
		mvc.perform(json(post(AuthEndpoints.REGISTER), """
				{"fullName":"Test User","email":"a@example.com","password":"kısa parola"}""").with(csrf()))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("PASSWORD_LENGTH"))
				.andExpect(jsonPath("$.field").value("password"))
				.andExpect(jsonPath("$.message").value(AuthError.PASSWORD_LENGTH.message))
				.andExpect(jsonPath("$.message", not(containsString("kısa parola"))));
	}

	@Test
	void serviceOutcomesMapToStableErrorCodes() throws Exception {
		doThrow(new AuthException(AuthError.REGISTRATION_CONFLICT)).when(authService).register(any(), anyString());
		mvc.perform(json(post(AuthEndpoints.REGISTER), REGISTRATION).with(csrf())).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("REGISTRATION_CONFLICT"))
				.andExpect(content("patient@example.com", false));

		when(authService.authenticate(any(), anyString())).thenThrow(new AuthException(AuthError.INVALID_CREDENTIALS));
		mvc.perform(json(post(AuthEndpoints.LOGIN), LOGIN).with(csrf())).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
				.andExpect(jsonPath("$.message").value("Email veya parola hatalı."));
		verify(sessionService, never()).establish(any(), any(), any());
	}

	@Test
	void rateLimitedRequestsAre429WithRetryGuidance() throws Exception {
		when(authService.authenticate(any(), anyString())).thenThrow(AuthException.rateLimited(900));
		mvc.perform(json(post(AuthEndpoints.LOGIN), LOGIN).with(csrf())).andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.code").value("RATE_LIMITED"))
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "900"));
	}

	@Test
	void storageFailuresAre503WithoutDetails() throws Exception {
		doThrow(new org.springframework.dao.DataAccessResourceFailureException("jdbc:mysql://secret-host password=x"))
				.when(authService).register(any(), anyString());
		mvc.perform(json(post(AuthEndpoints.REGISTER), REGISTRATION).with(csrf()))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("AUTH_UNAVAILABLE"))
				.andExpect(content("secret-host", false));
	}

	@Test
	@ExtendWith(OutputCaptureExtension.class)
	void sessionStorageFailuresOnAuthenticatedRequestsAre503AndChangeNothing(CapturedOutput output) throws Exception {
		MockHttpSession session = new MockHttpSession();
		SecurityContextImpl context = new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated("7", null,
				List.of(new SimpleGrantedAuthority("ROLE_PATIENT"))));
		session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
		when(sessions.find(session.getId()))
				.thenThrow(new DataAccessResourceFailureException("jdbc:mysql://secret-host password=x"));
		try {
			for (MockHttpServletRequestBuilder request : new MockHttpServletRequestBuilder[] {
					get(AuthEndpoints.ME).session(session), post(AuthEndpoints.LOGOUT).session(session).with(csrf()),
					post(AuthEndpoints.ACTIVITY).session(session).with(csrf()) }) {
				mvc.perform(request).andExpect(status().isServiceUnavailable())
						.andExpect(jsonPath("$.code").value("AUTH_UNAVAILABLE"))
						.andExpect(jsonPath("$.message").value(AuthError.AUTH_UNAVAILABLE.message))
						.andExpect(jsonPath("$.field").isEmpty())
						.andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
						.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
						.andExpect(content("secret-host", false)).andExpect(content("password", false));
			}
			// Nothing was revoked, renewed or read beyond the failed lookup: the session and its login survive.
			assertThat(session.isInvalid()).isFalse();
			assertThat(session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY))
					.isSameAs(context);
			verify(sessions, times(3)).find(session.getId());
			verifyNoMoreInteractions(sessions);
			verifyNoInteractions(authService, sessionService);
			assertThat(output).contains("Session validation is unavailable: DataAccessResourceFailureException")
					.doesNotContain("secret-host");

			// Once storage is back, the same session works again.
			Mockito.reset(sessions);
			when(sessions.find(session.getId())).thenReturn(Optional.of(
					new SessionAccount(7, "patient@example.com", "Test User", "PATIENT", true, Instant.now())));
			mvc.perform(get(AuthEndpoints.ME).session(session)).andExpect(status().isOk());
		}
		finally {
			Mockito.reset(sessions);
		}
	}

	@Test
	void unexpectedFailuresAre500WithoutDetails() throws Exception {
		doThrow(new IllegalStateException("internal detail")).when(authService).register(any(), anyString());
		mvc.perform(json(post(AuthEndpoints.REGISTER), REGISTRATION).with(csrf()))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
				.andExpect(content("internal detail", false));
	}

	@Test
	void preExistingPublicEndpointsNeedNoSession() throws Exception {
		mvc.perform(get("/api/ping")).andExpect(status().isNotFound()); // PingController is not in this slice
		mvc.perform(get("/actuator/health")).andExpect(status().isNotFound());
	}


    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void loginReturnsPersistedTcknStatus(boolean registered)
            throws Exception {

        when(authService.authenticate(any(), anyString()))
                .thenReturn(new Account(
                        7, "patient@example.invalid",
                        "Synthetic Patient", "$argon2id$x",
                        "PATIENT", true));

        when(tcknService.isRegistered(7L))
                .thenReturn(registered);

        mvc.perform(json(post(AuthEndpoints.LOGIN), LOGIN)
                .header(AuthTransport.TRANSPORT_HEADER, "native"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcknRegistered")
                        .value(registered))
                .andExpect(jsonPath("$.tckn").doesNotExist())
                .andExpect(jsonPath("$.tcknLookupHash").doesNotExist());

        InOrder order = Mockito.inOrder(
                authService, tcknService, sessionService);

        order.verify(authService).authenticate(any(), anyString());
        order.verify(tcknService).isRegistered(7L);
        order.verify(sessionService).establish(any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void meReturnsPersistedTcknStatus(boolean registered)
            throws Exception {

        MockHttpSession session = tcknStatusSession("PATIENT");

        try {
            when(tcknService.isRegistered(7L))
                    .thenReturn(registered);

            mvc.perform(get(AuthEndpoints.ME).session(session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.tcknRegistered")
                            .value(registered))
                    .andExpect(jsonPath("$.tckn").doesNotExist())
                    .andExpect(jsonPath("$.tcknEncrypted")
                            .doesNotExist());

            verify(tcknService).isRegistered(7L);
            verifyNoInteractions(sessionService);
        }
        finally {
            Mockito.reset(sessions);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "ADMIN", "HEALTHCARE_PERSONNEL" })
    void nonPatientRolesHaveNoTcknFlagOrLookup(String role)
            throws Exception {

        when(authService.authenticate(any(), anyString()))
                .thenReturn(new Account(
                        7, "staff@example.invalid",
                        "Synthetic Staff", "$argon2id$x",
                        role, true));

        MockHttpSession session = tcknStatusSession(role);

        try {
            mvc.perform(json(post(AuthEndpoints.LOGIN), LOGIN)
                    .header(AuthTransport.TRANSPORT_HEADER, "native"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.role").value(role))
                    .andExpect(jsonPath("$.tcknRegistered")
                            .doesNotExist());

            mvc.perform(get(AuthEndpoints.ME).session(session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.role").value(role))
                    .andExpect(jsonPath("$.tcknRegistered")
                            .doesNotExist());

            verifyNoInteractions(tcknService);
        }
        finally {
            Mockito.reset(sessions);
        }
    }

    @Test
    void tcknStatusStorageFailurePreventsLoginSession()
            throws Exception {

        when(authService.authenticate(any(), anyString()))
                .thenReturn(new Account(
                        7, "patient@example.invalid",
                        "Synthetic Patient", "$argon2id$x",
                        "PATIENT", true));

        when(tcknService.isRegistered(7L))
                .thenThrow(new DataAccessResourceFailureException(
                        "synthetic-tckn-storage-secret"));

        mvc.perform(json(post(AuthEndpoints.LOGIN), LOGIN)
                .header(AuthTransport.TRANSPORT_HEADER, "native"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code")
                        .value("AUTH_UNAVAILABLE"))
                .andExpect(header().doesNotExist(
                        AuthTransport.TOKEN_HEADER))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andExpect(content(
                        "synthetic-tckn-storage-secret", false));

        verifyNoInteractions(sessionService);
    }

    @Test
    void meStorageFailureDoesNotInventFalseStatus()
            throws Exception {

        MockHttpSession session = tcknStatusSession("PATIENT");

        try {
            when(tcknService.isRegistered(7L))
                    .thenThrow(new DataAccessResourceFailureException(
                            "synthetic-tckn-storage-secret"));

            mvc.perform(get(AuthEndpoints.ME).session(session))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code")
                            .value("AUTH_UNAVAILABLE"))
                    .andExpect(jsonPath("$.tcknRegistered")
                            .doesNotExist())
                    .andExpect(content(
                            "synthetic-tckn-storage-secret", false));

            assertThat(session.isInvalid()).isFalse();
            verifyNoInteractions(sessionService);
        }
        finally {
            Mockito.reset(sessions);
        }
    }

    private MockHttpSession tcknStatusSession(String role) {
        MockHttpSession session = new MockHttpSession();

        SecurityContextImpl context = new SecurityContextImpl(
                UsernamePasswordAuthenticationToken.authenticated(
                        "7", null,
                        List.of(new SimpleGrantedAuthority(
                                "ROLE_" + role))));

        session.setAttribute(
                HttpSessionSecurityContextRepository
                        .SPRING_SECURITY_CONTEXT_KEY,
                context);

        when(sessions.find(session.getId()))
                .thenReturn(Optional.of(
                        new SessionAccount(
                                7, "patient@example.invalid",
                                "Synthetic User", role,
                                true, Instant.now())));

        return session;
    }

	private static org.springframework.test.web.servlet.ResultMatcher content(String text, boolean present) {
		return result -> {
			String body = result.getResponse().getContentAsString();
			if (body.contains(text) != present) {
				throw new AssertionError("Response body " + (present ? "lacks " : "contains ") + "a forbidden value");
			}
		};
	}

	private static org.springframework.test.web.servlet.ResultMatcher noSession() {
		return result -> {
			if (result.getRequest().getSession(false) != null) {
				throw new AssertionError("The request created a session");
			}
		};
	}

	private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
		return request.contentType(MediaType.APPLICATION_JSON).characterEncoding("UTF-8").content(body);
	}
}
