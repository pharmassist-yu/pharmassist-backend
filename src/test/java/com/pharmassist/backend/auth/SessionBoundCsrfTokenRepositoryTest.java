package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;

/** M1: storing a CSRF token never creates a session; an existing session keeps working as before. */
class SessionBoundCsrfTokenRepositoryTest {

	private final SessionBoundCsrfTokenRepository repository = new SessionBoundCsrfTokenRepository();
	private final MockHttpServletResponse response = new MockHttpServletResponse();

	@Test
	void aTokenIsNotStoredWhenThereIsNoSession() {
		MockHttpServletRequest request = new MockHttpServletRequest();
		repository.saveToken(repository.generateToken(request), request, response);
		assertThat(request.getSession(false)).isNull();
		assertThat(repository.loadToken(request)).isNull();
	}

	@Test
	void aTokenIsStoredInAnExistingSessionAndCanBeRemoved() {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.getSession(true);
		CsrfToken token = repository.generateToken(request);
		repository.saveToken(token, request, response);
		assertThat(repository.loadToken(request).getToken()).isEqualTo(token.getToken());
		assertThat(token.getHeaderName()).isEqualTo("X-CSRF-TOKEN");

		repository.saveToken(null, request, response);
		assertThat(repository.loadToken(request)).isNull();
	}

	@Test
	void removingATokenWithoutASessionCreatesNone() {
		MockHttpServletRequest request = new MockHttpServletRequest();
		repository.saveToken(null, request, response);
		assertThat(request.getSession(false)).isNull();
	}

	@Test
	void everyGeneratedTokenIsUnique() {
		MockHttpServletRequest request = new MockHttpServletRequest();
		assertThat(repository.generateToken(request).getToken()).isNotEqualTo(repository.generateToken(request).getToken());
	}
}
