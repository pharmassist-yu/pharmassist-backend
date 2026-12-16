package com.pharmassist.backend.auth;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Caps authentication POST and TCKN registration request bodies at {@link #MAX_BODY_BYTES}
 * and other non-GET profile bodies at {@link #MAX_PROFILE_BODY_BYTES} before session or security processing.
 * A larger declared {@code Content-Length} is refused without reading; otherwise at most one byte
 * more than the limit is read, so chunked bodies are bounded too. Accepted bodies are passed on unchanged.
 *
 * <p>The largest valid registration body, with every character JSON-escaped, is about 3 KB, so the limit
 * never refuses a valid request.
 */
@Component
class AuthRequestBodyLimitFilter extends OncePerRequestFilter implements Ordered {

	static final int MAX_BODY_BYTES = 4_096;
	static final int MAX_PROFILE_BODY_BYTES = 8_192;
	/** After the transport check, before Spring Session and Spring Security. */
	static final int ORDER = AuthTransportFilter.ORDER + 5;

	private static final RequestMatcher LIMITED = new OrRequestMatcher(
			pathPattern(HttpMethod.POST, AuthEndpoints.BASE + "/**"),
			pathPattern(HttpMethod.PUT, AuthEndpoints.TCKN));
	private static final RequestMatcher PROFILE = pathPattern(ProfileEndpoints.ALL);

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		int limit = limit(request);
		if (limit < 0) {
			chain.doFilter(request, response);
			return;
		}
		if (request.getContentLengthLong() > limit) {
			AuthError.PAYLOAD_TOO_LARGE.write(response);
			return;
		}
		byte[] body = request.getInputStream().readNBytes(limit + 1);
		if (body.length > limit) {
			AuthError.PAYLOAD_TOO_LARGE.write(response);
			return;
		}
		chain.doFilter(new BufferedBodyRequest(request, body), response);
	}

	/** The byte limit for the request, or -1 when its body is not limited here. */
	private static int limit(HttpServletRequest request) {
		if (LIMITED.matches(request)) {
			return MAX_BODY_BYTES;
		}
		if (!HttpMethod.GET.matches(request.getMethod()) && PROFILE.matches(request)) {
			return MAX_PROFILE_BODY_BYTES;
		}
		return -1;
	}

	@Override
	public int getOrder() {
		return ORDER;
	}

	/** Serves the already read, size-checked body. */
	private static final class BufferedBodyRequest extends HttpServletRequestWrapper {

		private final byte[] body;

		BufferedBodyRequest(HttpServletRequest request, byte[] body) {
			super(request);
			this.body = body;
		}

		@Override
		public ServletInputStream getInputStream() {
			ByteArrayInputStream input = new ByteArrayInputStream(body);
			return new ServletInputStream() {

				@Override
				public int read() {
					return input.read();
				}

				@Override
				public int read(byte[] buffer, int offset, int length) {
					return input.read(buffer, offset, length);
				}

				@Override
				public boolean isFinished() {
					return input.available() == 0;
				}

				@Override
				public boolean isReady() {
					return true;
				}

				@Override
				public void setReadListener(ReadListener listener) {
					throw new UnsupportedOperationException("Asynchronous reads are not supported");
				}
			};
		}

		@Override
		public BufferedReader getReader() {
			String encoding = getCharacterEncoding();
			Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
			return new BufferedReader(new InputStreamReader(getInputStream(), charset));
		}

		@Override
		public int getContentLength() {
			return body.length;
		}

		@Override
		public long getContentLengthLong() {
			return body.length;
		}
	}
}
