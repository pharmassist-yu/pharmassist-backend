package com.pharmassist.backend.auth;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parses and normalizes authentication request bodies (docs/authentication.md §3, §6).
 *
 * <p>Every text value is Unicode NFC-normalized, so registration and login compare the same code points.
 * Passwords are never trimmed or truncated; lengths count Unicode code points. Only the documented fields
 * are accepted: a client-supplied {@code role} or any other extra field is rejected, never ignored.
 */
final class AccountInput {

	static final int PASSWORD_MIN_CODE_POINTS = 15;
	static final int PASSWORD_MAX_CODE_POINTS = 128;
	static final int FULL_NAME_MAX_CODE_POINTS = 100;
	static final int EMAIL_MAX_LENGTH = 254;
	private static final int EMAIL_LOCAL_MAX_LENGTH = 64;
	// ASCII addresses only: a dot-atom local part and a hostname with at least one dot.
	private static final Pattern EMAIL = Pattern.compile(
			"[a-z0-9!#$%&'*+/=?^_`{|}~-]+(\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*"
					+ "@[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+");
	private static final Set<String> REGISTRATION_FIELDS = Set.of("fullName", "email", "password");
	private static final Set<String> LOGIN_FIELDS = Set.of("email", "password");

	record Registration(String fullName, String email, String password) {
		@Override
		public String toString() {
			return "Registration[redacted]";
		}
	}

	record Login(String email, String password) {
		@Override
		public String toString() {
			return "Login[redacted]";
		}
	}

	private AccountInput() {
	}

	/** Structural and format validation; the password blocklist is applied separately by {@link PasswordPolicy}. */
	static Registration registration(Map<String, Object> body) {
		requireOnly(body, REGISTRATION_FIELDS);
		String fullName = normalizeFullName(text(body, "fullName"));
		if (!isValidFullName(fullName)) {
			throw new AuthException(AuthError.INVALID_FULL_NAME, "fullName");
		}
		String email = normalizeEmail(text(body, "email"));
		if (!isValidEmail(email)) {
			throw new AuthException(AuthError.INVALID_EMAIL, "email");
		}
		String password = normalizePassword(text(body, "password"));
		int length = codePoints(password);
		if (length < PASSWORD_MIN_CODE_POINTS || length > PASSWORD_MAX_CODE_POINTS) {
			throw new AuthException(AuthError.PASSWORD_LENGTH, "password");
		}
		return new Registration(fullName, email, password);
	}

	/** Login checks presence only; format problems answer with the generic invalid-credentials error. */
	static Login login(Map<String, Object> body) {
		requireOnly(body, LOGIN_FIELDS);
		String email = text(body, "email");
		String password = text(body, "password");
		if (email.isBlank() || password.isEmpty()) {
			throw new AuthException(AuthError.INVALID_REQUEST);
		}
		return new Login(normalizeEmail(email), normalizePassword(password));
	}

	static String normalizeEmail(String raw) {
		return Normalizer.normalize(raw, Normalizer.Form.NFC).strip().toLowerCase(Locale.ROOT);
	}

	static boolean isValidEmail(String email) {
		int at = email.lastIndexOf('@');
		return email.length() <= EMAIL_MAX_LENGTH && at > 0 && at <= EMAIL_LOCAL_MAX_LENGTH
				&& EMAIL.matcher(email).matches();
	}

	static String normalizeFullName(String raw) {
		return Normalizer.normalize(raw, Normalizer.Form.NFC).strip();
	}

	static boolean isValidFullName(String fullName) {
		int length = codePoints(fullName);
		return length >= 1 && length <= FULL_NAME_MAX_CODE_POINTS
				&& fullName.codePoints().noneMatch(c -> Character.isISOControl(c)
						|| Character.getType(c) == Character.SURROGATE || Character.getType(c) == Character.UNASSIGNED);
	}

	static String normalizePassword(String raw) {
		return Normalizer.normalize(raw, Normalizer.Form.NFC);
	}

	static int codePoints(String value) {
		return value.codePointCount(0, value.length());
	}

	private static void requireOnly(Map<String, Object> body, Set<String> allowed) {
		if (body == null || !allowed.containsAll(body.keySet())) {
			throw new AuthException(AuthError.INVALID_REQUEST);
		}
	}

	private static String text(Map<String, Object> body, String field) {
		// Unpaired surrogates cannot be encoded as UTF-8, so they could not be hashed or stored consistently.
		if (!(body.get(field) instanceof String value)
				|| value.codePoints().anyMatch(c -> Character.getType(c) == Character.SURROGATE)) {
			throw new AuthException(AuthError.INVALID_REQUEST, field);
		}
		return value;
	}
}
