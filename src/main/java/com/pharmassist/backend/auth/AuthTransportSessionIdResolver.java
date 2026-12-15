package com.pharmassist.backend.auth;

import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.session.web.http.CookieHttpSessionIdResolver;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.session.web.http.HeaderHttpSessionIdResolver;
import org.springframework.session.web.http.HttpSessionIdResolver;

/**
 * AUTH-03 dual resolver: native requests read and receive the session ID only in {@code X-Auth-Token}; web
 * requests only in a host-only {@code HttpOnly; Secure; SameSite=Strict; Path=/} session cookie without
 * Domain or Max-Age. Invalid (mixed) requests resolve no session at all.
 */
final class AuthTransportSessionIdResolver implements HttpSessionIdResolver {

	private final HeaderHttpSessionIdResolver header = HeaderHttpSessionIdResolver.xAuthToken();
	private final CookieHttpSessionIdResolver cookie = new CookieHttpSessionIdResolver();

	AuthTransportSessionIdResolver() {
		DefaultCookieSerializer serializer = new DefaultCookieSerializer();
		serializer.setCookieName(AuthTransport.SESSION_COOKIE);
		serializer.setCookiePath("/");
		serializer.setUseHttpOnlyCookie(true);
		serializer.setUseSecureCookie(true);
		serializer.setSameSite("Strict");
		serializer.setCookieMaxAge(-1);
		this.cookie.setCookieSerializer(serializer);
	}

	@Override
	public List<String> resolveSessionIds(HttpServletRequest request) {
		return switch (AuthTransport.of(request)) {
			case NATIVE -> header.resolveSessionIds(request);
			case WEB -> cookie.resolveSessionIds(request);
			case INVALID -> List.of();
		};
	}

	@Override
	public void setSessionId(HttpServletRequest request, HttpServletResponse response, String sessionId) {
		switch (AuthTransport.of(request)) {
			case NATIVE -> header.setSessionId(request, response, sessionId);
			case WEB -> cookie.setSessionId(request, response, sessionId);
			case INVALID -> {
			}
		}
	}

	@Override
	public void expireSession(HttpServletRequest request, HttpServletResponse response) {
		switch (AuthTransport.of(request)) {
			case NATIVE -> header.expireSession(request, response);
			case WEB -> cookie.expireSession(request, response);
			case INVALID -> {
			}
		}
	}
}
