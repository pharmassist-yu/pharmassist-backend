package com.pharmassist.backend.profile;

/** A rejected health profile request body mapped to a {@link ProfileError}; carries no stack trace. */
final class ProfileInputException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	final ProfileError error;
	final String field;

	ProfileInputException(ProfileError error) {
		this(error, null);
	}

	ProfileInputException(ProfileError error, String field) {
		super(error.name(), null, false, false);
		this.error = error;
		this.field = field;
	}
}
