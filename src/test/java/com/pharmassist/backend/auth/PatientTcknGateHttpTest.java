package com.pharmassist.backend.auth;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.servlet.FilterChain;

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
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.pharmassist.backend.auth.AuthSessionRepository.SessionAccount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Tests the TCKN prerequisite in the production security chain.
 *
 * Passing the gate must not grant access to endpoints that are
 * still denied by the ordinary authorization rules.
 */
@WebMvcTest(TcknController.class)
@Import(AuthSecurityTestSupport.class)
class PatientTcknGateHttpTest {

    private static final long ACCOUNT_ID = 7L;

    private static final String PROFILE = "/api/v1/profile";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private AuthSessionRepository sessions;

    @Autowired
    private TcknRepository repository;

    @MockitoBean
    private TcknService service;

    @AfterEach
    void resetSharedMocks() {
        Mockito.reset(sessions, repository);
    }

    private SessionAccount account(
            String role,
            boolean active,
            Instant lastActivity) {

        return new SessionAccount(
                ACCOUNT_ID,
                "patient@example.invalid",
                "Synthetic Account",
                role,
                active,
                lastActivity);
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
                        account(role, active, lastActivity)));

        return session;
    }

    @Test
    void anonymousProfileRequestIsUnauthorized()
            throws Exception {

        mvc.perform(get(PROFILE))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code")
                        .value("UNAUTHENTICATED"));

        verifyNoInteractions(repository, service);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/v1/profile",
            "/api/v1/profile/details",
            "/api/v1/profile/details/nested"
    })
    void unregisteredPatientCannotAccessProfile(String path)
            throws Exception {

        when(repository.isRegistered(ACCOUNT_ID))
                .thenReturn(false);

        mvc.perform(get(path)
                .session(session("PATIENT")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("TCKN_REQUIRED"))
                .andExpect(jsonPath("$.message")
                        .value(AuthError.TCKN_REQUIRED.message))
                .andExpect(jsonPath("$.field").isEmpty())
                .andExpect(header().string(
                        HttpHeaders.CACHE_CONTROL,
                        containsString("no-store")))
                .andExpect(header().string(
                        "X-Content-Type-Options",
                        "nosniff"));

        verify(repository).isRegistered(ACCOUNT_ID);
        verifyNoInteractions(service);
    }

    @Test
    void registeredPatientStillNeedsEndpointAuthorization()
            throws Exception {

        when(repository.isRegistered(ACCOUNT_ID))
                .thenReturn(true);

        mvc.perform(get(PROFILE + "/unmapped")
                .session(session("PATIENT")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("FORBIDDEN"));

        verify(repository).isRegistered(ACCOUNT_ID);
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ADMIN",
            "HEALTHCARE_PERSONNEL"
    })
    void nonPatientRolesCannotAccessPatientProfile(String role)
            throws Exception {

        mvc.perform(get(PROFILE)
                .session(session(role)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("FORBIDDEN"));

        verifyNoInteractions(repository, service);
    }

    @Test
    void expiredSessionIsRejectedBeforeTcknLookup()
            throws Exception {

        MockHttpSession session = session(
                "PATIENT",
                true,
                Instant.now().minusSeconds(1801));

        mvc.perform(get(PROFILE).session(session))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code")
                        .value("SESSION_EXPIRED"));

        assertThat(session.isInvalid()).isTrue();
        verifyNoInteractions(repository, service);
    }

    @Test
    void inactiveAccountIsRejectedBeforeTcknLookup()
            throws Exception {

        mvc.perform(get(PROFILE).session(
                session("PATIENT", false, Instant.now())))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code")
                        .value("UNAUTHENTICATED"));

        verifyNoInteractions(repository, service);
    }

    @Test
    void missingCsrfIsRejectedBeforeTcknLookup()
            throws Exception {

        mvc.perform(put(PROFILE)
                .session(session("PATIENT"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("CSRF_INVALID"));

        verifyNoInteractions(repository, service);
    }

    @Test
    void validCsrfCannotBypassMissingRegistration()
            throws Exception {

        when(repository.isRegistered(ACCOUNT_ID))
                .thenReturn(false);

        mvc.perform(put(PROFILE)
                .session(session("PATIENT"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code")
                        .value("TCKN_REQUIRED"));

        verify(repository).isRegistered(ACCOUNT_ID);
        verifyNoInteractions(service);
    }

    @Test
    void registrationEndpointDoesNotRequireExistingRegistration()
            throws Exception {

        // Artificial checksum fixture.
        String identifier = "10000000146";

        mvc.perform(put(AuthEndpoints.TCKN)
                .session(session("PATIENT"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"tckn\":\"" + identifier + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcknRegistered")
                        .value(true));

        verifyNoInteractions(repository);
        verify(service).register(ACCOUNT_ID, identifier);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void storageFailureFailsClosedWithoutSensitiveDetails(
            CapturedOutput output) throws Exception {

        String secret = "synthetic-gate-storage-secret";

        when(repository.isRegistered(ACCOUNT_ID))
                .thenThrow(new DataAccessResourceFailureException(
                        secret));

        mvc.perform(get(PROFILE)
                .session(session("PATIENT")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code")
                        .value("AUTH_UNAVAILABLE"))
                .andExpect(header().string(
                        HttpHeaders.CACHE_CONTROL,
                        containsString("no-store")))
                .andExpect(content().string(
                        not(containsString(secret))));

        assertThat(output)
                .contains("TCKN gate storage is unavailable:")
                .doesNotContain(secret);

        verifyNoInteractions(service);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void unexpectedFailureFailsClosedWithoutSensitiveDetails(
            CapturedOutput output) throws Exception {

        String secret = "synthetic-gate-internal-secret";

        when(repository.isRegistered(ACCOUNT_ID))
                .thenThrow(new IllegalStateException(secret));

        mvc.perform(get(PROFILE)
                .session(session("PATIENT")))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code")
                        .value("INTERNAL_ERROR"))
                .andExpect(content().string(
                        not(containsString(secret))));

        assertThat(output)
                .contains("Unexpected TCKN gate failure:")
                .doesNotContain(secret);

        verifyNoInteractions(service);
    }

    @Test
    void registeredPatientContinuesToNextFilter()
            throws Exception {

        PatientTcknGate gate = new PatientTcknGate(repository);

        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", PROFILE);

        request.setAttribute(
                AuthSessionGuard.ACCOUNT_ATTRIBUTE,
                account("PATIENT", true, Instant.now()));

        MockHttpServletResponse response =
                new MockHttpServletResponse();

        FilterChain next = mock(FilterChain.class);

        when(repository.isRegistered(ACCOUNT_ID))
                .thenReturn(true);

        gate.doFilter(request, response, next);

        verify(repository).isRegistered(ACCOUNT_ID);
        verify(next).doFilter(request, response);

        assertThat(response.getContentAsString()).isEmpty();
    }

    @Test
    void unregisteredPatientNeverReachesNextFilter()
            throws Exception {

        PatientTcknGate gate = new PatientTcknGate(repository);

        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", PROFILE);

        request.setAttribute(
                AuthSessionGuard.ACCOUNT_ATTRIBUTE,
                account("PATIENT", true, Instant.now()));

        MockHttpServletResponse response =
                new MockHttpServletResponse();

        FilterChain next = mock(FilterChain.class);

        when(repository.isRegistered(ACCOUNT_ID))
                .thenReturn(false);

        gate.doFilter(request, response, next);

        assertThat(response.getStatus()).isEqualTo(403);

        assertThat(response.getContentAsString())
                .contains("TCKN_REQUIRED");

        verify(repository).isRegistered(ACCOUNT_ID);
        verifyNoInteractions(next);
    }

    @Test
    void corsPreflightDoesNotRequireTcknLookup()
            throws Exception {

        PatientTcknGate gate = new PatientTcknGate(repository);

        MockHttpServletRequest request =
                new MockHttpServletRequest("OPTIONS", PROFILE);

        MockHttpServletResponse response =
                new MockHttpServletResponse();

        FilterChain next = mock(FilterChain.class);

        gate.doFilter(request, response, next);

        verify(next).doFilter(request, response);
        verifyNoInteractions(repository);
    }

    @Test
    void unrelatedPublicEndpointDoesNotRequireTcknLookup()
            throws Exception {

        PatientTcknGate gate = new PatientTcknGate(repository);

        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/ping");

        MockHttpServletResponse response =
                new MockHttpServletResponse();

        FilterChain next = mock(FilterChain.class);

        gate.doFilter(request, response, next);

        verify(next).doFilter(request, response);
        verifyNoInteractions(repository);
    }
}
