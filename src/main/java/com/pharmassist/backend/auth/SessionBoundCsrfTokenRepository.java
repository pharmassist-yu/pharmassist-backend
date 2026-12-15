package com.pharmassist.backend.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;

/**
 * Session-stored CSRF tokens that never create a session.
 *
 * <p>When a CSRF-protected request has no stored token, Spring Security generates one and saves it before
 * the check fails. With {@link HttpSessionCsrfTokenRepository} alone that save creates a session, so every
 * cookie-less web POST would persist an anonymous {@code spring_session} row. Here a token is stored only in
 * a session that already exists; the unsaved token was never sent to anyone, so the request is still
 * rejected with {@code CSRF_INVALID}. Sessions are created only by login and by the rate-limited
 * {@code GET /csrf} ({@link AuthSessionService#ensureWebSession}).
 */
final class SessionBoundCsrfTokenRepository implements CsrfTokenRepository {

	private final HttpSessionCsrfTokenRepository delegate = new HttpSessionCsrfTokenRepository();

	@Override
	public CsrfToken generateToken(HttpServletRequest request) {
		return delegate.generateToken(request);
	}

	@Override
	public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
		if (token == null || request.getSession(false) != null) {
			delegate.saveToken(token, request, response);
		}
	}

	@Override
	public CsrfToken loadToken(HttpServletRequest request) {
		return delegate.loadToken(request);
	}
}
