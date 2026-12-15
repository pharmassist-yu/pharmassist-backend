package com.pharmassist.backend.auth;

import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Classifies a request by its session-credential transport (docs/authentication.md, AUTH-03).
 *
 * <ul>
 * <li>Native: the request carries {@code X-Auth-Token}, or, before login, {@code X-Auth-Transport: native}.
 * The session ID travels only in the {@code X-Auth-Token} header.</li>
 * <li>Web: neither header. The session ID travels only in the host-only {@link #SESSION_COOKIE}, and every
 * state-changing request needs a CSRF token.</li>
 * <li>Invalid: a native header together with the session cookie, a repeated or blank native header, or an
 * unknown transport value. Such requests are rejected before any session is resolved.</li>
 * </ul>
 *
 * <p>The native marker never waives CSRF for a cookie: a request that carries the session cookie is either
 * web (CSRF required) or invalid. A browser can only add the marker cross-origin after a CORS preflight.
 */
final class AuthTransport {

	static final String TOKEN_HEADER = "X-Auth-Token";
	static final String TRANSPORT_HEADER = "X-Auth-Transport";
	static final String NATIVE_TRANSPORT = "native";
	/** {@code __Host-} makes browsers require Secure, Path=/ and no Domain attribute. */
	static final String SESSION_COOKIE = "__Host-pharmassist_session";

	enum Kind {
		WEB, NATIVE, INVALID
	}

	private AuthTransport() {
	}

	static Kind of(HttpServletRequest request) {
		List<String> tokens = values(request.getHeaders(TOKEN_HEADER));
		List<String> transports = values(request.getHeaders(TRANSPORT_HEADER));
		if (tokens.size() > 1 || transports.size() > 1) {
			return Kind.INVALID;
		}
		if (!transports.isEmpty() && !NATIVE_TRANSPORT.equals(transports.get(0))) {
			return Kind.INVALID;
		}
		if (!tokens.isEmpty() && tokens.get(0).isBlank()) {
			return Kind.INVALID;
		}
		boolean nativeClient = !tokens.isEmpty() || !transports.isEmpty();
		if (nativeClient && hasSessionCookie(request)) {
			return Kind.INVALID;
		}
		return nativeClient ? Kind.NATIVE : Kind.WEB;
	}

	static boolean hasSessionCookie(HttpServletRequest request) {
		Cookie[] cookies = request.getCookies();
		if (cookies == null) {
			return false;
		}
		for (Cookie cookie : cookies) {
			if (SESSION_COOKIE.equals(cookie.getName())) {
				return true;
			}
		}
		return false;
	}

	private static List<String> values(Enumeration<String> headers) {
		return headers == null ? List.of() : Collections.list(headers);
	}
}
