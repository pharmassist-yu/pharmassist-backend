package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** L2: authentication POST bodies are capped before anything downstream reads them. */
class AuthRequestBodyLimitFilterTest {

	private static final int LIMIT = AuthRequestBodyLimitFilter.MAX_BODY_BYTES;

	private final AuthRequestBodyLimitFilter filter = new AuthRequestBodyLimitFilter();

	@Test
	void aBodyOfExactlyTheLimitIsPassedOnUnchanged() throws Exception {
		byte[] body = jsonOfSize(LIMIT);
		Downstream downstream = run(post(AuthEndpoints.LOGIN, body), new MockHttpServletResponse());
		assertThat(downstream.called()).isTrue();
		assertThat(downstream.body()).isEqualTo(body);
		assertThat(downstream.contentLength()).isEqualTo(LIMIT);
	}

	@Test
	void aNormalBodyIsReadableAsBytesAndAsText() throws Exception {
		byte[] body = "{\"email\":\"patient@example.com\",\"password\":\"kırmızı kapı ve mavi bisiklet\"}"
				.getBytes(StandardCharsets.UTF_8);
		MockHttpServletRequest request = post(AuthEndpoints.REGISTER, body);
		request.setCharacterEncoding("UTF-8");
		AtomicReference<String> text = new AtomicReference<>();
		filter.doFilter(request, new MockHttpServletResponse(), (forwarded, response) -> text
				.set(((HttpServletRequest) forwarded).getReader().readLine()));
		assertThat(text.get()).isEqualTo(new String(body, StandardCharsets.UTF_8));
	}

	@Test
	void oneByteOverTheLimitIsRefusedWith413() throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		Downstream downstream = run(post(AuthEndpoints.LOGIN, jsonOfSize(LIMIT + 1)), response);
		assertThat(downstream.called()).isFalse();
		assertTooLarge(response);
	}

	@Test
	void aLargeDeclaredLengthIsRefusedWithoutReadingTheBody() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", AuthEndpoints.REGISTER) {

			@Override
			public long getContentLengthLong() {
				return 50L * 1024 * 1024;
			}

			@Override
			public ServletInputStream getInputStream() {
				throw new AssertionError("The body must not be read");
			}
		};
		MockHttpServletResponse response = new MockHttpServletResponse();
		assertThat(run(request, response).called()).isFalse();
		assertTooLarge(response);
	}

	@Test
	void aChunkedBodyWithoutContentLengthIsBoundedToo() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", AuthEndpoints.LOGIN) {

			@Override
			public long getContentLengthLong() {
				return -1;
			}

			@Override
			public int getContentLength() {
				return -1;
			}
		};
		request.setContent(jsonOfSize(LIMIT * 4));
		MockHttpServletResponse response = new MockHttpServletResponse();
		assertThat(run(request, response).called()).isFalse();
		assertTooLarge(response);
	}

	@Test
	void everyAuthenticationPostIsLimited() throws Exception {
		for (String path : new String[] { AuthEndpoints.REGISTER, AuthEndpoints.LOGIN, AuthEndpoints.LOGOUT,
				AuthEndpoints.ACTIVITY, AuthEndpoints.BASE + "/unknown" }) {
			MockHttpServletResponse response = new MockHttpServletResponse();
			assertThat(run(post(path, jsonOfSize(LIMIT + 1)), response).called()).as(path).isFalse();
			assertThat(response.getStatus()).as(path).isEqualTo(413);
		}
	}

	@Test
	void otherRequestsAreNotTouched() throws Exception {
		MockHttpServletRequest csrf = new MockHttpServletRequest("GET", AuthEndpoints.CSRF);
		csrf.setContent(jsonOfSize(LIMIT + 1));
		assertThat(run(csrf, new MockHttpServletResponse()).body()).hasSize(LIMIT + 1);
		assertThat(run(post("/api/medications/search", jsonOfSize(LIMIT + 1)), new MockHttpServletResponse()).body())
				.hasSize(LIMIT + 1);
	}

	@Test
	void profileWritesHaveTheirOwn8192ByteLimit() throws Exception {
		int profileLimit = AuthRequestBodyLimitFilter.MAX_PROFILE_BODY_BYTES;
		assertThat(profileLimit).isEqualTo(8_192);
		for (String method : new String[] { "POST", "PUT", "PATCH", "DELETE" }) {
			for (String path : new String[] { "/api/v1/profile", "/api/v1/profile/medications/5" }) {
				Downstream accepted = run(request(method, path, jsonOfSize(profileLimit)), new MockHttpServletResponse());
				assertThat(accepted.body()).as(method + " " + path).hasSize(profileLimit);
				MockHttpServletResponse response = new MockHttpServletResponse();
				assertThat(run(request(method, path, jsonOfSize(profileLimit + 1)), response).called())
						.as(method + " " + path).isFalse();
				assertTooLarge(response);
			}
		}
	}

	@Test
	void profileBodiesAreCountedNotTakenFromContentLength() throws Exception {
		int profileLimit = AuthRequestBodyLimitFilter.MAX_PROFILE_BODY_BYTES;
		for (long declared : new long[] { -1, 10 }) {
			MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/v1/profile/demographics") {

				@Override
				public long getContentLengthLong() {
					return declared;
				}

				@Override
				public int getContentLength() {
					return (int) declared;
				}
			};
			request.setContent(jsonOfSize(profileLimit * 4));
			MockHttpServletResponse response = new MockHttpServletResponse();
			assertThat(run(request, response).called()).as("declared " + declared).isFalse();
			assertTooLarge(response);
		}
	}

	@Test
	void profileReadsAndOtherPathsAreNotLimitedByTheProfileRule() throws Exception {
		int profileLimit = AuthRequestBodyLimitFilter.MAX_PROFILE_BODY_BYTES;
		assertThat(run(request("GET", "/api/v1/profile", jsonOfSize(profileLimit + 1)), new MockHttpServletResponse())
				.body()).hasSize(profileLimit + 1);
		assertThat(run(request("PUT", "/api/v1/profiles", jsonOfSize(profileLimit + 1)), new MockHttpServletResponse())
				.body()).hasSize(profileLimit + 1);
	}

	@Test
	void authenticationPostsKeepThe4096ByteLimit() throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		assertThat(run(post(AuthEndpoints.LOGIN, jsonOfSize(LIMIT + 1)), response).called()).isFalse();
		assertThat(LIMIT).isEqualTo(4_096);
		assertTooLarge(response);
	}

	private static MockHttpServletRequest request(String method, String path, byte[] body) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, path);
		request.setContentType("application/json");
		request.setContent(body);
		return request;
	}

	private static void assertTooLarge(MockHttpServletResponse response) throws Exception {
		assertThat(response.getStatus()).isEqualTo(413);
		assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
		assertThat(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(
				"{\"code\":\"PAYLOAD_TOO_LARGE\",\"message\":\"İstek gövdesi çok büyük.\",\"field\":null}");
	}

	/** A JSON object of exactly {@code size} bytes: {@code {"email":"aaa…"}}. */
	static byte[] jsonOfSize(int size) {
		String prefix = "{\"email\":\"";
		String suffix = "\"}";
		char[] padding = new char[size - prefix.length() - suffix.length()];
		Arrays.fill(padding, 'a');
		return (prefix + new String(padding) + suffix).getBytes(StandardCharsets.US_ASCII);
	}

	private static MockHttpServletRequest post(String path, byte[] body) {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
		request.setContentType("application/json");
		request.setContent(body);
		return request;
	}

	private Downstream run(MockHttpServletRequest request, MockHttpServletResponse response) throws Exception {
		AtomicReference<Downstream> seen = new AtomicReference<>(new Downstream(false, null, -1));
		filter.doFilter(request, response, (forwarded, ignored) -> {
			HttpServletRequest http = (HttpServletRequest) forwarded;
			seen.set(new Downstream(true, http.getInputStream().readAllBytes(), http.getContentLengthLong()));
		});
		return seen.get();
	}

	private record Downstream(boolean called, byte[] body, long contentLength) {
	}
}
