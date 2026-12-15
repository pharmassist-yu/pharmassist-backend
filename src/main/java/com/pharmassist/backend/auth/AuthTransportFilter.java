package com.pharmassist.backend.auth;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rejects mixed or malformed credential transports (for example a session cookie together with
 * {@code X-Auth-Token}) before Spring Session resolves any session or Spring Security runs.
 */
@Component
class AuthTransportFilter extends OncePerRequestFilter implements Ordered {

	static final int ORDER = SessionRepositoryFilter.DEFAULT_ORDER - 10;

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		if (AuthTransport.of(request) == AuthTransport.Kind.INVALID) {
			AuthError.MIXED_AUTH_TRANSPORT.write(response);
			return;
		}
		chain.doFilter(request, response);
	}

	@Override
	public int getOrder() {
		return ORDER;
	}
}
