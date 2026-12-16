package com.pharmassist.backend.auth;

import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import com.pharmassist.backend.auth.AuthSessionRepository.SessionAccount;

/**
 * SCRUM-130: immutable TCKN registration for authenticated patients.
 *
 * The account identity always comes from the validated server session.
 * Responses never contain an identifier, ciphertext or lookup hash.
 */
@RestController
public class TcknController {

    private static final Log log =
            LogFactory.getLog(TcknController.class);

    private static final AuthenticationTrustResolver TRUST =
            new AuthenticationTrustResolverImpl();

    private static final JsonMapper STRICT_JSON =
            JsonMapper.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .build();

    private final TcknService service;

    TcknController(TcknService service) {
        this.service = service;
    }

    @PutMapping(
            value = AuthEndpoints.TCKN,
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('PATIENT')")
    ResponseEntity<RegistrationResponse> register(
            @RequestBody byte[] body,
            HttpServletRequest request) {

        SessionAccount account = currentPatient(request);

        String tckn = parseIdentifier(body);

        service.register(account.accountId(), tckn);

        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(new RegistrationResponse(true));
    }

    private static SessionAccount currentPatient(
            HttpServletRequest request) {

        if (!(request.getAttribute(
                AuthSessionGuard.ACCOUNT_ATTRIBUTE)
                instanceof SessionAccount account)) {

            throw new AuthException(
                    AuthError.UNAUTHENTICATED);
        }

        if (!account.active()
                || !"PATIENT".equals(account.role())) {

            throw new AuthException(AuthError.FORBIDDEN);
        }

        return account;
    }

    private static String parseIdentifier(byte[] body) {
        Map<?, ?> fields;

        try {
            fields = STRICT_JSON.readValue(body, Map.class);
        }
        catch (JacksonException malformed) {
            // Parser errors can contain submitted identity data.
            // Never propagate their message or cause.
            throw new AuthException(
                    AuthError.INVALID_REQUEST);
        }

        if (fields == null
                || fields.size() != 1
                || !fields.containsKey("tckn")) {

            throw new AuthException(
                    AuthError.INVALID_REQUEST);
        }

        if (!(fields.get("tckn") instanceof String tckn)) {
            throw new AuthException(
                    AuthError.INVALID_REQUEST, "tckn");
        }

        // No normalization, trimming or numeric coercion.
        // The service counts the attempt before TCKN validation.
        return tckn;
    }

    @ExceptionHandler(AuthException.class)
    ResponseEntity<AuthError.Body> authFailure(
            AuthException failure) {

        ResponseEntity.BodyBuilder response =
                errorResponse(failure.error.status);

        if (failure.retryAfterSeconds > 0) {
            response.header(
                    HttpHeaders.RETRY_AFTER,
                    Long.toString(failure.retryAfterSeconds));
        }

        return response.body(
                failure.error.body(failure.field));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<AuthError.Body> unreadable() {
        return errorResponse(400)
                .body(AuthError.INVALID_REQUEST.body(null));
    }

    @ExceptionHandler({
            DataAccessException.class,
            CannotCreateTransactionException.class
    })
    ResponseEntity<AuthError.Body> unavailable(
            Exception failure) {

        log.warn("TCKN storage is unavailable: "
                + failure.getClass().getSimpleName());

        return errorResponse(
                HttpStatus.SERVICE_UNAVAILABLE.value())
                .body(AuthError.AUTH_UNAVAILABLE.body(null));
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<AuthError.Body> denied() {

        AuthError error = TRUST.isAuthenticated(
                SecurityContextHolder.getContext()
                        .getAuthentication())
                ? AuthError.FORBIDDEN
                : AuthError.UNAUTHENTICATED;

        return errorResponse(error.status)
                .body(error.body(null));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<AuthError.Body> unexpected(
            RuntimeException failure) {

        // Do not log exception messages, causes, request bodies
        // or stack traces containing submitted identifiers.

        log.error("Unexpected TCKN registration failure: "
                + failure.getClass().getName());

        return errorResponse(500)
                .body(AuthError.INTERNAL_ERROR.body(null));
    }

    private static ResponseEntity.BodyBuilder errorResponse(
            int status) {

        return ResponseEntity.status(status)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff");
    }

    record RegistrationResponse(boolean tcknRegistered) {
    }
}
