package com.pharmassist.backend.auth;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pharmassist.backend.auth.AuthSessionRepository.SessionAccount;
import com.pharmassist.backend.auth.UserAccountRepository.Account;

/**
 * Sprint 5 authentication API (docs/authentication.md §6). The session credential is never returned in JSON:
 * native clients receive it in {@code X-Auth-Token}, web clients in the session cookie.
 */
@RestController
@RequestMapping(AuthEndpoints.BASE)
public class AuthController {

	private static final Log log = LogFactory.getLog(AuthController.class);
	private static final AuthenticationTrustResolver TRUST = new AuthenticationTrustResolverImpl();
	static final String REGISTERED_MESSAGE = "Kayıt başarılı. Giriş yapabilirsiniz.";

	private final AuthService authService;
	private final AuthSessionService sessionService;
	private final ClientAddress clientAddress;
	private final TcknService tcknService;

	AuthController(AuthService authService, AuthSessionService sessionService,
			ClientAddress clientAddress, TcknService tcknService) {
		this.authService = authService;
		this.sessionService = sessionService;
		this.clientAddress = clientAddress;
		this.tcknService = tcknService;
	}

	/** Public patient registration: the role is always PATIENT and no session is created. */
	@PostMapping(value = "/register", consumes = MediaType.APPLICATION_JSON_VALUE,
			produces = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<MessageResponse> register(@RequestBody Map<String, Object> body, HttpServletRequest request) {
		authService.register(AccountInput.registration(body), clientAddress.of(request));
		return ResponseEntity.status(HttpStatus.CREATED).body(new MessageResponse(REGISTERED_MESSAGE));
	}

	@PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE,
			produces = MediaType.APPLICATION_JSON_VALUE)
	LoginResponse login(@RequestBody Map<String, Object> body, HttpServletRequest request,
			HttpServletResponse response) {
		Account account = authService.authenticate(AccountInput.login(body), clientAddress.of(request));
		Boolean registered = tcknRegistered(account.id(), account.role());
		sessionService.establish(account, request, response);
		return new LoginResponse(Long.toString(account.id()), account.fullName(), account.role(),
				registered);
	}

	@PostMapping("/logout")
	@PreAuthorize("isAuthenticated()")
	ResponseEntity<Void> logout(HttpServletRequest request) {
		sessionService.revoke(request);
		return ResponseEntity.noContent().build();
	}

	/** Reads the account without renewing the idle deadline. */
	@GetMapping(value = "/me", produces = MediaType.APPLICATION_JSON_VALUE)
	@PreAuthorize("isAuthenticated()")
	MeResponse me(HttpServletRequest request) {
		SessionAccount account = currentAccount(request);
		return new MeResponse(Long.toString(account.accountId()), account.fullName(), account.email(), account.role(),
				tcknRegistered(account.accountId(), account.role()));
	}

	/** Qualifying UI activity: the only request, besides login, that moves the idle deadline. */
	@PostMapping("/activity")
	@PreAuthorize("isAuthenticated()")
	ResponseEntity<Void> activity(HttpServletRequest request) {
		if (!sessionService.renew(request, currentAccount(request))) {
			throw new AuthException(AuthError.SESSION_EXPIRED);
		}
		return ResponseEntity.noContent().build();
	}

	/**
	 * Web CSRF token, before and after login; does not renew the idle deadline. Native requests need no CSRF
	 * token, so they are refused without touching or creating a session. The token is read only after
	 * {@link AuthSessionService#ensureWebSession}, so it is stored in that session.
	 */
	@GetMapping(value = "/csrf", produces = MediaType.APPLICATION_JSON_VALUE)
	CsrfResponse csrf(CsrfToken token, HttpServletRequest request) {
		if (AuthTransport.of(request) != AuthTransport.Kind.WEB) {
			throw new AuthException(AuthError.CSRF_NOT_APPLICABLE);
		}
		sessionService.ensureWebSession(request, clientAddress.of(request));
		return new CsrfResponse(token.getHeaderName(), token.getToken());
	}

	@ExceptionHandler(AuthException.class)
	ResponseEntity<AuthError.Body> authFailure(AuthException failure) {
		ResponseEntity.BodyBuilder response = ResponseEntity.status(failure.error.status);
		if (failure.retryAfterSeconds > 0) {
			response.header(HttpHeaders.RETRY_AFTER, Long.toString(failure.retryAfterSeconds));
		}
		return response.body(failure.error.body(failure.field));
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	ResponseEntity<AuthError.Body> unreadable() {
		return ResponseEntity.badRequest().body(AuthError.INVALID_REQUEST.body(null));
	}

	@ExceptionHandler({ DataAccessException.class, CannotCreateTransactionException.class })
	ResponseEntity<AuthError.Body> unavailable(Exception failure) {
		log.warn("Authentication storage is unavailable: " + failure.getClass().getSimpleName());
		return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(AuthError.AUTH_UNAVAILABLE.body(null));
	}

	/** Method-security denials: anonymous callers get 401, authenticated ones 403. */
	@ExceptionHandler(AccessDeniedException.class)
	ResponseEntity<AuthError.Body> denied() {
		AuthError error = TRUST.isAuthenticated(SecurityContextHolder.getContext().getAuthentication())
				? AuthError.FORBIDDEN : AuthError.UNAUTHENTICATED;
		return ResponseEntity.status(error.status).body(error.body(null));
	}

	/** Only the exception type is logged: messages of storage errors can contain submitted values. */
	@ExceptionHandler(RuntimeException.class)
	ResponseEntity<AuthError.Body> unexpected(RuntimeException failure) {
		log.error("Unexpected authentication failure: " + failure.getClass().getName());
		return ResponseEntity.internalServerError().body(AuthError.INTERNAL_ERROR.body(null));
	}

	private static SessionAccount currentAccount(HttpServletRequest request) {
		if (!(request.getAttribute(AuthSessionGuard.ACCOUNT_ATTRIBUTE) instanceof SessionAccount account)) {
			throw new AuthException(AuthError.UNAUTHENTICATED);
		}
		return account;
	}

	/** Patient-only flag backed by the current persisted registration state. */
	private Boolean tcknRegistered(long accountId, String role) {
		return "PATIENT".equals(role) ? tcknService.isRegistered(accountId) : null;
	}

	record MessageResponse(String message) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	record LoginResponse(String userId, String fullName, String role, Boolean tcknRegistered) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	record MeResponse(String userId, String fullName, String email, String role, Boolean tcknRegistered) {
	}

	record CsrfResponse(String headerName, String token) {
	}
}
