package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** AUTH-03: transport classification and the dual session ID resolver. */
class AuthTransportTest {

	private final AuthTransportSessionIdResolver resolver = new AuthTransportSessionIdResolver();

	@Test
	void classifiesWebNativeAndInvalidRequests() {
		assertThat(AuthTransport.of(request())).isEqualTo(AuthTransport.Kind.WEB);
		assertThat(AuthTransport.of(withCookie(request()))).isEqualTo(AuthTransport.Kind.WEB);
		assertThat(AuthTransport.of(withToken(request(), "id"))).isEqualTo(AuthTransport.Kind.NATIVE);
		assertThat(AuthTransport.of(withMarker(request(), "native"))).isEqualTo(AuthTransport.Kind.NATIVE);
		assertThat(AuthTransport.of(withMarker(withToken(request(), "id"), "native"))).isEqualTo(AuthTransport.Kind.NATIVE);
	}

	@Test
	void mixedOrMalformedTransportsAreInvalid() {
		assertThat(AuthTransport.of(withCookie(withToken(request(), "id")))).isEqualTo(AuthTransport.Kind.INVALID);
		assertThat(AuthTransport.of(withCookie(withMarker(request(), "native")))).isEqualTo(AuthTransport.Kind.INVALID);
		assertThat(AuthTransport.of(withMarker(request(), "web"))).isEqualTo(AuthTransport.Kind.INVALID);
		assertThat(AuthTransport.of(withMarker(request(), "NATIVE"))).isEqualTo(AuthTransport.Kind.INVALID);
		assertThat(AuthTransport.of(withToken(request(), " "))).isEqualTo(AuthTransport.Kind.INVALID);
		MockHttpServletRequest twoTokens = withToken(request(), "a");
		twoTokens.addHeader(AuthTransport.TOKEN_HEADER, "b");
		assertThat(AuthTransport.of(twoTokens)).isEqualTo(AuthTransport.Kind.INVALID);
	}

	@Test
	void unrelatedCookiesDoNotMakeANativeRequestMixed() {
		MockHttpServletRequest request = withToken(request(), "id");
		request.setCookies(new Cookie("theme", "dark"));
		assertThat(AuthTransport.of(request)).isEqualTo(AuthTransport.Kind.NATIVE);
	}

	@Test
	void nativeSessionIdsTravelOnlyInTheHeader() {
		MockHttpServletRequest request = withMarker(request(), "native");
		MockHttpServletResponse response = new MockHttpServletResponse();
		resolver.setSessionId(request, response, "session-id");
		assertThat(response.getHeader(AuthTransport.TOKEN_HEADER)).isEqualTo("session-id");
		assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
		assertThat(resolver.resolveSessionIds(withToken(request(), "session-id"))).containsExactly("session-id");

		MockHttpServletResponse expired = new MockHttpServletResponse();
		resolver.expireSession(withToken(request(), "session-id"), expired);
		assertThat(expired.getHeader(AuthTransport.TOKEN_HEADER)).isEmpty();
	}

	@Test
	void webSessionIdsTravelOnlyInAHostOnlyStrictHttpOnlySecureCookie() {
		MockHttpServletResponse response = new MockHttpServletResponse();
		resolver.setSessionId(request(), response, "session-id");
		assertThat(response.getHeader(AuthTransport.TOKEN_HEADER)).isNull();
		String cookie = response.getHeader(HttpHeaders.SET_COOKIE);
		assertThat(cookie).startsWith(AuthTransport.SESSION_COOKIE + "=").contains("; Path=/").contains("; Secure")
				.contains("; HttpOnly").contains("; SameSite=Strict").doesNotContainIgnoringCase("Domain=")
				.doesNotContainIgnoringCase("Max-Age").doesNotContainIgnoringCase("Expires").doesNotContain("session-id");

		MockHttpServletResponse expired = new MockHttpServletResponse();
		resolver.expireSession(request(), expired);
		assertThat(expired.getHeader(HttpHeaders.SET_COOKIE)).startsWith(AuthTransport.SESSION_COOKIE + "=;")
				.contains("Max-Age=0");
	}

	@Test
	void invalidRequestsResolveNoSessionAndReceiveNoCredential() {
		MockHttpServletRequest mixed = withCookie(withToken(request(), "id"));
		assertThat(resolver.resolveSessionIds(mixed)).isEmpty();
		MockHttpServletResponse response = new MockHttpServletResponse();
		resolver.setSessionId(mixed, response, "session-id");
		assertThat(response.getHeaderNames()).isEmpty();
	}

	private static MockHttpServletRequest request() {
		return new MockHttpServletRequest("POST", "/api/v1/auth/login");
	}

	private static MockHttpServletRequest withToken(MockHttpServletRequest request, String token) {
		request.addHeader(AuthTransport.TOKEN_HEADER, token);
		return request;
	}

	private static MockHttpServletRequest withMarker(MockHttpServletRequest request, String value) {
		request.addHeader(AuthTransport.TRANSPORT_HEADER, value);
		return request;
	}

	private static MockHttpServletRequest withCookie(MockHttpServletRequest request) {
		request.setCookies(new Cookie(AuthTransport.SESSION_COOKIE, "c2Vzc2lvbg"));
		return request;
	}
}
