package com.pharmassist.backend.auth;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.filter.OncePerRequestFilter;

import com.pharmassist.backend.auth.AuthSessionRepository.SessionAccount;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

/**
 * SCRUM-130: server-side registration prerequisite for patient
 * profile endpoints.
 *
 * Runs after session validation and CSRF protection.
 * Passing this gate does not grant authorization: the normal
 * security rules must still permit the requested endpoint.
 *
 * This filter is installed only in the security chain.
 * It must not also be registered as a servlet component.
 */
final class PatientTcknGate extends OncePerRequestFilter {

    private static final Log log =
            LogFactory.getLog(PatientTcknGate.class);

    private static final RequestMatcher PROFILE =
            new OrRequestMatcher(
                    pathPattern(ProfileEndpoints.BASE),
                    pathPattern(ProfileEndpoints.ALL));

    private static final String VERIFIED_OWNER = PatientTcknGate.class.getName() + ".owner";

    static boolean verified(HttpServletRequest request, long owner) {
        return Long.valueOf(owner).equals(request.getAttribute(VERIFIED_OWNER));
    }

    private final TcknRepository repository;

    PatientTcknGate(TcknRepository repository) {
        this.repository = repository;
    }

    @Override
    protected boolean shouldNotFilter(
            HttpServletRequest request) {

        // Preserve CORS preflight and allow registration
        // without requiring a registration that does not exist.
        // Other methods on the registration path are still
        // controlled by the normal deny-by-default rules.

        return "OPTIONS".equals(request.getMethod())
                || !PROFILE.matches(request)
                || ProfileEndpoints.isRegistration(request);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain)
            throws ServletException, IOException {

        if (!(request.getAttribute(
                AuthSessionGuard.ACCOUNT_ATTRIBUTE)
                instanceof SessionAccount account)) {

            AuthError.UNAUTHENTICATED.write(response);
            return;
        }

        if (!account.active()) {
            AuthError.UNAUTHENTICATED.write(response);
            return;
        }

        if (!"PATIENT".equals(account.role())) {
            AuthError.FORBIDDEN.write(response);
            return;
        }

        final boolean registered;

        try {
            registered = repository.isRegistered(
                    account.accountId());
        }
        catch (DataAccessException
                | CannotCreateTransactionException unavailable) {

            log.warn("TCKN gate storage is unavailable: "
                    + unavailable.getClass().getSimpleName());

            AuthError.AUTH_UNAVAILABLE.write(response);
            return;
        }
        catch (RuntimeException unexpected) {

            log.error("Unexpected TCKN gate failure: "
                    + unexpected.getClass().getName());

            AuthError.INTERNAL_ERROR.write(response);
            return;
        }

        if (!registered) {
            AuthError.TCKN_REQUIRED.write(response);
            return;
        }

        // Registration is a necessary condition, not a grant
        // of access. Continue to endpoint authorization.

        request.setAttribute(VERIFIED_OWNER, account.accountId());
        try {
            chain.doFilter(request, response);
        } finally {
            request.removeAttribute(VERIFIED_OWNER);
        }
    }
}
