package com.pharmassist.backend.profile;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

import java.io.IOException;
import java.util.OptionalLong;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.pharmassist.backend.auth.ProfileEndpoints;
import com.pharmassist.backend.auth.TcknRegistrationStatus;

/**
 * Runs after Spring Security's filter chain (order -100), so a request
 * reaching it has already passed authentication, {@code hasRole("PATIENT")} and CSRF. It then requires a
 * canonical account id from {@code Authentication.getName()} ({@code 401 UNAUTHENTICATED} otherwise) and a
 * registered TCKN ({@code 403 TCKN_REQUIRED} otherwise).
 *
 * <p>Require one status provider and the account-bound proof from PatientTcknGate.
 * Persistence independently rechecks registration before accessing protected records.
 */
@Component
class ProfileAccessFilter extends OncePerRequestFilter implements Ordered {

	/** After Spring Security ({@code spring.security.filter.order}, default -100). */
	static final int ORDER = 0;

	private static final RequestMatcher PROFILE = pathPattern(ProfileEndpoints.ALL);

	private final ObjectProvider<TcknRegistrationStatus> tcknStatus;
	private final SecurityContextHolderStrategy holder = SecurityContextHolder.getContextHolderStrategy();

	ProfileAccessFilter(ObjectProvider<TcknRegistrationStatus> tcknStatus) {
		this.tcknStatus = tcknStatus;
	}

	/** CORS preflight and other OPTIONS requests carry no data and keep their pre-existing public handling. */
	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return HttpMethod.OPTIONS.matches(request.getMethod()) || !PROFILE.matches(request)
				|| ProfileEndpoints.isRegistration(request);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		OptionalLong accountId = ProfileAccount.id(holder.getContext().getAuthentication());
		if (accountId.isEmpty() || !ProfileEndpoints.hasPatientSession(request, accountId.getAsLong())) {
			ProfileError.UNAUTHENTICATED.write(response);
			return;
		}
		try {
			TcknRegistrationStatus status = ProfileConfiguration.soleProvider(tcknStatus);
			if (status == null || !ProfileEndpoints.hasVerifiedRegistration(request, accountId.getAsLong())) {
				ProfileError.TCKN_REQUIRED.write(response);
				return;
			}
		}
		catch (RuntimeException unavailable) {
			ProfileError.PROFILE_UNAVAILABLE.write(response);
			return;
		}
		chain.doFilter(request, response);
	}

	@Override
	public int getOrder() {
		return ORDER;
	}
}
