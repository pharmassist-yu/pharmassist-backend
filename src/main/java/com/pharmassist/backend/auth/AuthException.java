package com.pharmassist.backend.auth;

/** An expected authentication outcome mapped to an {@link AuthError} response; carries no stack trace. */
final class AuthException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	final AuthError error;
	final String field;
	final long retryAfterSeconds;

	AuthException(AuthError error) {
		this(error, null, 0);
	}

	AuthException(AuthError error, String field) {
		this(error, field, 0);
	}

	private AuthException(AuthError error, String field, long retryAfterSeconds) {
		super(error.name(), null, false, false);
		this.error = error;
		this.field = field;
		this.retryAfterSeconds = retryAfterSeconds;
	}

	static AuthException rateLimited(long retryAfterSeconds) {
		return new AuthException(AuthError.RATE_LIMITED, null, Math.max(1, retryAfterSeconds));
	}
}
