package com.pharmassist.backend.auth;

import java.io.IOException;
import java.time.Clock;
import java.util.Optional;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.filter.OncePerRequestFilter;

import com.pharmassist.backend.auth.AuthSessionRepository.SessionAccount;

/**
 * Runs on every request with an authenticated session, before CSRF and authorization: the session must still
 * have its activity row, the account must be active with an unchanged role, and the 30-minute idle deadline
 * must not have passed. Otherwise the session is revoked; protected endpoints answer 401, public ones continue
 * anonymously. This check never renews the deadline.
 */
final class AuthSessionGuard extends OncePerRequestFilter {

	static final String ACCOUNT_ATTRIBUTE = AuthSessionGuard.class.getName() + ".account";
	private static final Log log = LogFactory.getLog(AuthSessionGuard.class);

	private final AuthSessionRepository sessions;
	private final Clock clock;
	private final SecurityContextHolderStrategy holder = SecurityContextHolder.getContextHolderStrategy();

	AuthSessionGuard(AuthSessionRepository sessions, Clock clock) {
		this.sessions = sessions;
		this.clock = clock;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		Authentication authentication = holder.getContext().getAuthentication();
		if (authentication instanceof UsernamePasswordAuthenticationToken && authentication.isAuthenticated()) {
			HttpSession session = request.getSession(false);
			Optional<SessionAccount> account;
			try {
				account = session == null ? Optional.empty() : sessions.find(session.getId());
			}
			catch (DataAccessException | CannotCreateTransactionException unavailable) {
				log.warn("Session validation is unavailable: " + unavailable.getClass().getSimpleName());
				AuthError.AUTH_UNAVAILABLE.write(response);
				return;
			}
			AuthError rejection = rejection(authentication, account, clock);
			if (rejection != null) {
				if (session != null) {
					try {
						session.invalidate();
					}
					catch (IllegalStateException alreadyInvalidated) {
						// Already revoked.
					}
				}
				holder.setContext(holder.createEmptyContext());
				if (!AuthEndpoints.PUBLIC.matches(request)) {
					rejection.write(response);
					return;
				}
			}
			else {
				request.setAttribute(ACCOUNT_ATTRIBUTE, account.get());
			}
		}
		chain.doFilter(request, response);
	}

	static AuthError rejection(Authentication authentication, Optional<SessionAccount> found, Clock clock) {
		if (found.isEmpty()) {
			return AuthError.UNAUTHENTICATED;
		}
		SessionAccount account = found.get();
		boolean sameRole = authentication.getAuthorities().stream()
				.anyMatch(authority -> ("ROLE_" + account.role()).equals(authority.getAuthority()));
		if (!account.active() || !sameRole || !Long.toString(account.accountId()).equals(authentication.getName())) {
			return AuthError.UNAUTHENTICATED;
		}
		return AuthTime.withinIdleDeadline(account.lastActivityAt(), clock.instant()) ? null : AuthError.SESSION_EXPIRED;
	}
}
