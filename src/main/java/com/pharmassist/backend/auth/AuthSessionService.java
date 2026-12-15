package com.pharmassist.backend.auth;

import java.time.Clock;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

import com.pharmassist.backend.auth.AuthSessionRepository.SessionAccount;
import com.pharmassist.backend.auth.UserAccountRepository.Account;

/**
 * Session lifecycle on top of Spring Session JDBC: login always starts a new session (new primary and session
 * ID, so any earlier anonymous or authenticated session is revoked), logout revokes the current one.
 */
@Component
class AuthSessionService {

	private final AuthSessionRepository sessions;
	private final SecurityContextRepository contexts;
	private final AuthRateLimiter limiter;
	private final Clock clock;
	private final SecurityContextHolderStrategy holder = SecurityContextHolder.getContextHolderStrategy();

	AuthSessionService(AuthSessionRepository sessions, SecurityContextRepository contexts, AuthRateLimiter limiter,
			Clock clock) {
		this.sessions = sessions;
		this.contexts = contexts;
		this.limiter = limiter;
		this.clock = clock;
	}

	/**
	 * Gives a web request a session to hold its CSRF token. An existing session, anonymous or authenticated,
	 * is reused without counting. A new anonymous session is a database row, so its creation is first
	 * admitted by the {@link RateLimitScope#ANONYMOUS_SESSION_IP} limit; a refused request writes no session.
	 */
	void ensureWebSession(HttpServletRequest request, String clientIp) {
		if (request.getSession(false) == null) {
			limiter.acquire(RateLimitScope.ANONYMOUS_SESSION_IP, clientIp);
			request.getSession(true);
		}
	}

	/**
	 * Replaces any current session with a new one holding only the security context, and starts its idle
	 * deadline. The principal is the account ID; credentials are never stored in the session. Flush mode
	 * {@code immediate} writes the session row before the activity row references it.
	 */
	void establish(Account account, HttpServletRequest request, HttpServletResponse response) {
		invalidate(request.getSession(false));
		HttpSession session = request.getSession(true);
		SecurityContext context = holder.createEmptyContext();
		context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(Long.toString(account.id()), null,
				List.of(new SimpleGrantedAuthority("ROLE_" + account.role()))));
		holder.setContext(context);
		contexts.saveContext(context, request, response);
		if (sessions.start(session.getId(), account.id(), clock.instant()) != 1) {
			throw new IllegalStateException("The new session row was not found");
		}
	}

	/** Deletes the current session; its attributes and activity row are removed by the V5 cascades. */
	void revoke(HttpServletRequest request) {
		invalidate(request.getSession(false));
		holder.setContext(holder.createEmptyContext());
	}

	/** Atomic, forward-only renewal; an expired or revoked session is revoked here instead of renewed. */
	boolean renew(HttpServletRequest request, SessionAccount account) {
		HttpSession session = request.getSession(false);
		if (session != null && sessions.renew(session.getId(), account.accountId(), clock.instant())) {
			return true;
		}
		revoke(request);
		return false;
	}

	private static void invalidate(HttpSession session) {
		if (session == null) {
			return;
		}
		try {
			session.invalidate();
		}
		catch (IllegalStateException alreadyInvalidated) {
			// Nothing left to revoke.
		}
	}
}
