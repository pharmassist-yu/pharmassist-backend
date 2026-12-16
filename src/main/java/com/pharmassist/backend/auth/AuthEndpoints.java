package com.pharmassist.backend.auth;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/** Paths and request rules shared by the security chain, the session guard and the controller. */
final class AuthEndpoints {

	static final String BASE = "/api/v1/auth";
	static final String REGISTER = BASE + "/register";
	static final String LOGIN = BASE + "/login";
	static final String LOGOUT = BASE + "/logout";
	static final String ME = BASE + "/me";
	static final String ACTIVITY = BASE + "/activity";
	static final String CSRF = BASE + "/csrf";
	static final String TCKN = "/api/v1/profile/tckn";

	/**
	 * Read-only endpoints that were public before SCRUM-132 and stay public. Every method reaches Spring MVC, so
	 * unsupported methods still answer 405; they change no state, so they need no CSRF token.
	 */
	static final RequestMatcher PRE_EXISTING_PUBLIC = new OrRequestMatcher(pathPattern("/api/ping"),
			pathPattern("/api/medications/search"), pathPattern("/api/medications/{id}"),
			pathPattern(HttpMethod.GET, "/actuator/health"));

	/** Everything reachable without a session; anything not listed here or below is denied. */
	static final RequestMatcher PUBLIC = new OrRequestMatcher(PRE_EXISTING_PUBLIC,
			pathPattern(HttpMethod.POST, REGISTER), pathPattern(HttpMethod.POST, LOGIN),
			pathPattern(HttpMethod.GET, CSRF), pathPattern(HttpMethod.OPTIONS, "/api/**"), pathPattern("/error"));

	private AuthEndpoints() {
	}

	/** Every state-changing web request needs a CSRF token; native header-transport requests carry no cookie. */
	static boolean requiresCsrf(HttpServletRequest request) {
		String method = request.getMethod();
		if ("GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method) || "TRACE".equals(method)
				|| PRE_EXISTING_PUBLIC.matches(request)) {
			return false;
		}
		return AuthTransport.of(request) != AuthTransport.Kind.NATIVE;
	}
}
