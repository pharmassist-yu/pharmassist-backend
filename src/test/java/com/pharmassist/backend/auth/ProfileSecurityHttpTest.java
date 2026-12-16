package com.pharmassist.backend.auth;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.pharmassist.backend.auth.AuthSessionRepository.SessionAccount;

/**
 * SCRUM-133 step 2: the production security chain, body-size filter and TCKN gate in front of
 * {@code /api/v1/profile/**}. A test-only probe controller stands in for the profile endpoints; the TCKN lookup
 * is a controlled stub that answers {@code false} unless a test says otherwise. No database is needed.
 */
@WebMvcTest(ProfileSecurityHttpTest.ProbeController.class)
@Import({ AuthSecurityTestSupport.class, ProfileSecurityHttpTest.ProbeController.class })
class ProfileSecurityHttpTest {

	private static final String PROBE = ProfileEndpoints.BASE + "/demographics";
	private static final int LIMIT = 8_192;

	@Autowired
	MockMvc mvc;

	@Autowired
	AuthSessionRepository sessions;

	@MockitoBean
	TcknRepository tckn;

	@AfterEach
	void resetSharedSessionMock() {
		Mockito.reset(sessions);
	}

	@Test
	void anonymousRequestsAre401() throws Exception {
		mvc.perform(get(ProfileEndpoints.BASE)).andExpect(error(401, "UNAUTHENTICATED"));
		mvc.perform(get(PROBE)).andExpect(error(401, "UNAUTHENTICATED"));
		mvc.perform(json(put(PROBE), "{}").with(csrf())).andExpect(error(401, "UNAUTHENTICATED"));
		verify(tckn, never()).isRegistered(anyLong());
	}

	@ParameterizedTest
	@ValueSource(strings = { "HEALTHCARE_PERSONNEL", "ADMIN" })
	void otherRolesAre403BeforeTheTcknGate(String role) throws Exception {
		when(tckn.isRegistered(anyLong())).thenReturn(true);
		MockHttpSession session = signedIn(7, role);
		mvc.perform(get(ProfileEndpoints.BASE).session(session)).andExpect(error(403, "FORBIDDEN"));
		mvc.perform(json(put(PROBE), "{}").session(session).with(csrf())).andExpect(error(403, "FORBIDDEN"));
		mvc.perform(patch(PROBE).session(session).with(csrf())).andExpect(error(403, "FORBIDDEN"));
		verify(tckn, never()).isRegistered(anyLong());
	}

	@Test
	void webWritesWithoutCsrfAre403BeforeTheTcknGate() throws Exception {
		when(tckn.isRegistered(anyLong())).thenReturn(true);
		MockHttpSession session = signedIn(7, "PATIENT");
		mvc.perform(json(put(PROBE), "{}").session(session)).andExpect(error(403, "CSRF_INVALID"));
		mvc.perform(json(put(PROBE), "{}").session(session).with(csrf().useInvalidToken()))
				.andExpect(error(403, "CSRF_INVALID"));
		verify(tckn, never()).isRegistered(anyLong());
	}

	@Test
	void patientWithoutTcknIs403TcknRequired() throws Exception {
		MockHttpSession session = signedIn(7, "PATIENT");
		mvc.perform(get(ProfileEndpoints.BASE).session(session)).andExpect(error(403, "TCKN_REQUIRED"))
				.andExpect(jsonPath("$.field").isEmpty());
		mvc.perform(json(put(PROBE), "{}").session(session).with(csrf())).andExpect(error(403, "TCKN_REQUIRED"));
		verify(tckn, Mockito.times(2)).isRegistered(7);
	}

	@Test
	void patientWithRegisteredTcknReachesTheProfile() throws Exception {
		when(tckn.isRegistered(7)).thenReturn(true);
		MockHttpSession session = signedIn(7, "PATIENT");
		mvc.perform(get(ProfileEndpoints.BASE).session(session)).andExpect(status().isOk())
				.andExpect(content().string("7"));
		mvc.perform(json(put(PROBE), "{}").session(session).with(csrf())).andExpect(status().isOk())
				.andExpect(content().string("7:2"));
	}

	@Test
	void accountIdComesOnlyFromTheAuthenticationName() throws Exception {
		when(tckn.isRegistered(anyLong())).thenReturn(true);
		MockHttpSession session = signedIn(42, "PATIENT");
		mvc.perform(json(put(PROBE + "?accountId=99"), "{\"accountId\":99}").session(session).with(csrf()))
				.andExpect(status().isOk()).andExpect(content().string("42:16"));
		verify(tckn).isRegistered(42);
		verify(tckn, never()).isRegistered(99);
	}

	@ParameterizedTest
	@ValueSource(strings = { "patient@example.com", "007", "-7", "+7", "0", " 7", "99999999999999999999" })
	void anAuthenticationNameThatIsNotAnAccountIdIs401(String name) throws Exception {
		// The session guard checks only session-backed logins; any other Authentication must still be refused.
		Authentication patient = new TestingAuthenticationToken(name, null, "ROLE_PATIENT");
		when(tckn.isRegistered(anyLong())).thenReturn(true);
		mvc.perform(get(ProfileEndpoints.BASE).with(authentication(patient))).andExpect(error(401, "UNAUTHENTICATED"));
		verify(tckn, never()).isRegistered(anyLong());
	}

	@Test
	void aBodyOfExactlyTheLimitIsAccepted() throws Exception {
		when(tckn.isRegistered(7)).thenReturn(true);
		mvc.perform(json(put(PROBE), jsonOfSize(LIMIT)).session(signedIn(7, "PATIENT")).with(csrf()))
				.andExpect(status().isOk()).andExpect(content().string("7:" + LIMIT));
	}

	@Test
	void aBodyOverTheLimitIs413BeforeAnySecurityCheck() throws Exception {
		when(tckn.isRegistered(anyLong())).thenReturn(true);
		mvc.perform(json(put(PROBE), jsonOfSize(LIMIT + 1)).session(signedIn(7, "PATIENT")).with(csrf()))
				.andExpect(error(413, "PAYLOAD_TOO_LARGE"));
		// Refused before the session and CSRF checks, as for the authentication endpoints.
		mvc.perform(json(put(PROBE), jsonOfSize(LIMIT + 1))).andExpect(error(413, "PAYLOAD_TOO_LARGE"));
		verify(tckn, never()).isRegistered(anyLong());
	}

	@Test
	void theLimitCountsUtf8BytesNotCharacters() throws Exception {
		when(tckn.isRegistered(7)).thenReturn(true);
		// 4097 two-byte characters: under 8192 characters' worth of text, over 8192 bytes.
		String body = "\"" + "ş".repeat(4_096) + "\"";
		mvc.perform(json(put(PROBE), body).session(signedIn(7, "PATIENT")).with(csrf()))
				.andExpect(error(413, "PAYLOAD_TOO_LARGE"));
	}

	@Test
	void denyAllStillCoversEverythingElse() throws Exception {
		when(tckn.isRegistered(anyLong())).thenReturn(true);
		MockHttpSession session = signedIn(7, "PATIENT");
		mvc.perform(get("/api/v1/profiles").session(session)).andExpect(error(403, "FORBIDDEN"));
		mvc.perform(get("/api/v1/other").session(session)).andExpect(error(403, "FORBIDDEN"));
		mvc.perform(get("/api/v1/other")).andExpect(error(401, "UNAUTHENTICATED"));
	}

	private MockHttpSession signedIn(long accountId, String role) {
		MockHttpSession session = new MockHttpSession();
		session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
				new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated(Long.toString(accountId), null,
						List.of(new SimpleGrantedAuthority("ROLE_" + role)))));
		when(sessions.find(session.getId())).thenReturn(Optional.of(
				new SessionAccount(accountId, "patient@example.com", "Test User", role, true, Instant.now())));
		return session;
	}

	private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
		return request.contentType("application/json").content(body.getBytes(StandardCharsets.UTF_8));
	}

	private static String jsonOfSize(int size) {
		return new String(AuthRequestBodyLimitFilterTest.jsonOfSize(size), StandardCharsets.US_ASCII);
	}

	private static org.springframework.test.web.servlet.ResultMatcher error(int status, String code) {
		return result -> {
			status().is(status).match(result);
			jsonPath("$.code").value(code).match(result);
			header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("no-store")).match(result);
		};
	}

	/** Stands in for the profile endpoints: echoes the account id and the body size in bytes. */
	@RestController
	static class ProbeController {

		@GetMapping(ProfileEndpoints.BASE)
		String profile(Authentication authentication) {
			return authentication.getName();
		}

		@PutMapping(PROBE)
		String write(@RequestBody byte[] body, Authentication authentication) {
			return authentication.getName() + ":" + body.length;
		}
	}
}
