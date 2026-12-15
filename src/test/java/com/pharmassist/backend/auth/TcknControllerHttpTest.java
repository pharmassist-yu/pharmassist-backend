package com.pharmassist.backend.auth;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.mockito.Mockito;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.pharmassist.backend.auth.AuthSessionRepository.SessionAccount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * SCRUM-130 HTTP contract using the production security chain.
 * No real database or government identity lookup is required.
 */
@WebMvcTest(TcknController.class)
@Import(AuthSecurityTestSupport.class)
class TcknControllerHttpTest {

    private static final long ACCOUNT_ID = 7L;

    // Artificial checksum fixture.
    private static final String TCKN = "10000000146";

    private static final String BODY =
            "{\"tckn\":\"" + TCKN + "\"}";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private AuthSessionRepository sessions;

    @MockitoBean
    private TcknService service;

    @AfterEach
    void resetSessionLookup() {
        Mockito.reset(sessions);
    }

    private MockHttpSession session(String role) {
        return session(role, true, Instant.now());
    }

    private MockHttpSession session(
            String role,
            boolean active,
            Instant lastActivity) {

        MockHttpSession session = new MockHttpSession();

        SecurityContextImpl context = new SecurityContextImpl(
                UsernamePasswordAuthenticationToken.authenticated(
                        Long.toString(ACCOUNT_ID),
                        null,
                        List.of(new SimpleGrantedAuthority(
                                "ROLE_" + role))));

        session.setAttribute(
                HttpSessionSecurityContextRepository
                        .SPRING_SECURITY_CONTEXT_KEY,
                context);

        when(sessions.find(session.getId()))
                .thenReturn(Optional.of(
                        new SessionAccount(
                                ACCOUNT_ID,
                                "patient@example.invalid",
                                "Synthetic Patient",
                                role,
                                active,
                                lastActivity)));

        return session;
    }

    private MockHttpServletRequestBuilder json(String body) {
        return put(AuthEndpoints.TCKN)
                .contentType(MediaType.APPLICATION_JSON)
                .characterEncoding("UTF-8")
                .content(body);
    }

    private MockHttpServletRequestBuilder web(String body) {
        return json(body)
                .session(session("PATIENT"))
                .with(csrf());
    }

    @Test
    void webPatientCanRegisterWithCsrf() throws Exception {
        mvc.perform(web(BODY))
                .andExpect(status().isOk())
                .andExpect(content().json(
                        "{\"tcknRegistered\":true}"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(header().string(
                        HttpHeaders.CACHE_CONTROL,
                        containsString("no-store")))
                .andExpect(header().string(
                        "X-Content-Type-Options",
                        "nosniff"))
                .andExpect(content().string(
                        not(containsString(TCKN))));

        verify(service).register(ACCOUNT_ID, TCKN);
        verifyNoMoreInteractions(service);
    }

    @Test
    void nativePatientCanRegisterWithoutCsrf() throws Exception {
        MockHttpSession session = session("PATIENT");

        mvc.perform(json(BODY)
                .session(session)
                .header(AuthTransport.TOKEN_HEADER,
                        session.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcknRegistered")
                        .value(true))
                .andExpect(header().doesNotExist(
                        AuthTransport.TOKEN_HEADER))
                .andExpect(header().doesNotExist(
                        HttpHeaders.SET_COOKIE));

        verify(service).register(ACCOUNT_ID, TCKN);
    }

    @Test
    void anonymousNativeRequestIsUnauthorized() throws Exception {
        mvc.perform(json(BODY)
                .header(AuthTransport.TOKEN_HEADER,
                        "unknown-session"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code")
                        .value("UNAUTHENTICATED"));

        verifyNoInteractions(service);
    }

    @Test
    void expiredSessionCannotRegister() throws Exception {
        MockHttpSession session = session(
                "PATIENT",
                true,
                Instant.now().minusSeconds(1801));

        mvc.perform(json(BODY)
                .session(session)
                .header(AuthTransport.TOKEN_HEADER,
                        session.getId()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code")
                        .value("SESSION_EXPIRED"));

        assertThat(session.isInvalid()).isTrue();
        verifyNoInteractions(service);
    }

    @Test
    void inactiveAccountCannotRegister() throws Exception {
        MockHttpSession session = session(
                "PATIENT", false, Instant.now());

        mvc.perform(json(BODY)
                .session(session)
                .header(AuthTransport.TOKEN_HEADER,
                        session.getId()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code")
                        .value("UNAUTHENTICATED"));

        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ADMIN",
            "HEALTHCARE_PERSONNEL"
    })
    void nonPatientRolesAreForbidden(String role)
            throws Exception {

        mvc.perform(json(BODY)
                .session(session(role))
                .with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("FORBIDDEN"));

        verifyNoInteractions(service);
    }

    @Test
    void webRequestWithoutCsrfIsForbidden() throws Exception {
        mvc.perform(json(BODY)
                .session(session("PATIENT")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("CSRF_INVALID"));

        verifyNoInteractions(service);
    }

    @Test
    void invalidCsrfTokenIsForbidden() throws Exception {
        mvc.perform(json(BODY)
                .session(session("PATIENT"))
                .with(csrf().useInvalidToken()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("CSRF_INVALID"));

        verifyNoInteractions(service);
    }

    @Test
    void mixedAuthenticationTransportIsRejected()
            throws Exception {

        mvc.perform(json(BODY)
                .header(AuthTransport.TOKEN_HEADER, "token")
                .cookie(new Cookie(
                        AuthTransport.SESSION_COOKIE,
                        "c2Vzc2lvbg")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code")
                        .value("MIXED_AUTH_TRANSPORT"));

        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "{}",
            "null",
            "[]",
            "not json",
            "{\"tckn\":12345678901}",
            "{\"tckn\":null}",
            "{\"tckn\":true}",
            "{\"tckn\":[]}",
            "{\"tckn\":{}}",
            "{\"tckn\":\"10000000146\",\"accountId\":99}",
            "{\"tckn\":\"10000000146\",\"role\":\"ADMIN\"}",
            "{\"tckn\":\"10000000146\",\"tckn\":\"19000000088\"}",
            "{\"tckn\":\"10000000146\"} {}"
    })
    void malformedBodiesNeverReachService(String body)
            throws Exception {

        mvc.perform(web(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code")
                        .value("INVALID_REQUEST"))
                .andExpect(header().string(
                        HttpHeaders.CACHE_CONTROL,
                        containsString("no-store")));

        verifyNoInteractions(service);
    }

    @Test
    void invalidIdentifierMapsTo400WithField()
            throws Exception {

        String invalid = "invalid-synthetic-identifier";

        doThrow(new AuthException(
                AuthError.INVALID_TCKN, "tckn"))
                .when(service)
                .register(ACCOUNT_ID, invalid);

        mvc.perform(web(
                "{\"tckn\":\"" + invalid + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code")
                        .value("INVALID_TCKN"))
                .andExpect(jsonPath("$.field")
                        .value("tckn"))
                .andExpect(jsonPath("$.message")
                        .value(AuthError.INVALID_TCKN.message))
                .andExpect(content().string(
                        not(containsString(invalid))));

        verify(service).register(ACCOUNT_ID, invalid);
    }

    @Test
    void conflictResponseContainsNoIdentifierOrOwner()
            throws Exception {

        doThrow(new AuthException(
                AuthError.TCKN_REGISTRATION_CONFLICT))
                .when(service)
                .register(ACCOUNT_ID, TCKN);

        mvc.perform(web(BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code")
                        .value("TCKN_REGISTRATION_CONFLICT"))
                .andExpect(jsonPath("$.message")
                        .value(AuthError
                                .TCKN_REGISTRATION_CONFLICT.message))
                .andExpect(jsonPath("$.field").isEmpty())
                .andExpect(jsonPath("$.accountId")
                        .doesNotExist())
                .andExpect(content().string(
                        not(containsString(TCKN))));
    }

    @Test
    void oversizedRequestIsRejectedBeforeSessionAndCsrf()
            throws Exception {

        byte[] body = new byte[
                AuthRequestBodyLimitFilter.MAX_BODY_BYTES + 1];

        mvc.perform(put(AuthEndpoints.TCKN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
                .andExpect(status().is(413))
                .andExpect(jsonPath("$.code")
                        .value("PAYLOAD_TOO_LARGE"));

        verifyNoInteractions(service, sessions);
    }

    @Test
    void exactBodySizeLimitStillAllowsValidRequest()
            throws Exception {

        String padded = BODY + " ".repeat(
                AuthRequestBodyLimitFilter.MAX_BODY_BYTES
                        - BODY.length());

        assertThat(padded.length())
                .isEqualTo(
                        AuthRequestBodyLimitFilter.MAX_BODY_BYTES);

        mvc.perform(web(padded))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcknRegistered")
                        .value(true));

        verify(service).register(ACCOUNT_ID, TCKN);
    }

    @Test
    void unsupportedMediaTypeIs415() throws Exception {
        mvc.perform(put(AuthEndpoints.TCKN)
                .contentType(MediaType.TEXT_PLAIN)
                .content(BODY)
                .session(session("PATIENT"))
                .with(csrf()))
                .andExpect(status().isUnsupportedMediaType());

        verifyNoInteractions(service);
    }

    @Test
    void rateLimitedResponseIncludesRetryAfter()
            throws Exception {

        doThrow(AuthException.rateLimited(900))
                .when(service)
                .register(ACCOUNT_ID, TCKN);

        mvc.perform(web(BODY))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code")
                        .value("RATE_LIMITED"))
                .andExpect(header().string(
                        HttpHeaders.RETRY_AFTER, "900"))
                .andExpect(content().string(
                        not(containsString(TCKN))));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void storageFailureIsSanitized(CapturedOutput output)
            throws Exception {

        String secret = "synthetic-storage-secret";

        doThrow(new DataAccessResourceFailureException(
                secret + " " + TCKN))
                .when(service)
                .register(ACCOUNT_ID, TCKN);

        mvc.perform(web(BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code")
                        .value("AUTH_UNAVAILABLE"))
                .andExpect(content().string(
                        not(containsString(secret))))
                .andExpect(content().string(
                        not(containsString(TCKN))));

        assertThat(output)
                .contains("TCKN storage is unavailable:")
                .doesNotContain(secret)
                .doesNotContain(TCKN);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void unexpectedFailureIsSanitized(CapturedOutput output)
            throws Exception {

        String secret = "synthetic-internal-secret";

        doThrow(new IllegalStateException(
                secret + " " + TCKN))
                .when(service)
                .register(ACCOUNT_ID, TCKN);

        mvc.perform(web(BODY))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code")
                        .value("INTERNAL_ERROR"))
                .andExpect(content().string(
                        not(containsString(secret))))
                .andExpect(content().string(
                        not(containsString(TCKN))));

        assertThat(output)
                .contains("Unexpected TCKN registration failure:")
                .doesNotContain(secret)
                .doesNotContain(TCKN);
    }

    @Test
    void otherMethodsRemainDeniedByDefault()
            throws Exception {

        MockHttpSession session = session("PATIENT");

        mvc.perform(get(AuthEndpoints.TCKN)
                .session(session))
                .andExpect(status().isForbidden());

        mvc.perform(post(AuthEndpoints.TCKN)
                .session(session)
                .with(csrf()))
                .andExpect(status().isForbidden());

        mvc.perform(delete(AuthEndpoints.TCKN)
                .session(session)
                .with(csrf()))
                .andExpect(status().isForbidden());

        verifyNoInteractions(service);
    }
}
