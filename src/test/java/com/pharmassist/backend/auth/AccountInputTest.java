package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** SCRUM-132: request parsing, Unicode NFC handling and the password length policy (AUTH-04). */
class AccountInputTest {

	private static final String PASSWORD = "uzun bir parola cümlesi";

	@Test
	void registrationNormalizesEmailAndNameButKeepsThePasswordExactly() {
		var registration = AccountInput.registration(body("  Gül Test  ", "  Patient@Example.COM ",
				"  a passphrase with spaces  "));
		assertThat(registration.fullName()).isEqualTo("Gül Test");
		assertThat(registration.email()).isEqualTo("patient@example.com");
		assertThat(registration.password()).isEqualTo("  a passphrase with spaces  ");
	}

	@Test
	void decomposedAndComposedPasswordsNormalizeToTheSameValue() {
		String composed = "Çiçekli şifre ğüöı İŞ";
		String decomposed = "Çiçekli şifre ğüöı İŞ";
		assertThat(decomposed).isNotEqualTo(composed);
		assertThat(AccountInput.normalizePassword(decomposed)).isEqualTo(composed);
		assertThat(AccountInput.registration(body("Test User", "a@example.com", decomposed)).password())
				.isEqualTo(composed);
	}

	@Test
	void passwordLengthCountsCodePointsAfterNormalization() {
		// 15 decomposed letters are 30 UTF-16 units but 15 code points after NFC.
		String fifteen = "ç".repeat(15);
		assertThat(AccountInput.registration(body("Test User", "a@example.com", fifteen)).password()).hasSize(15);
		// 128 emoji are 256 UTF-16 units and still allowed; 129 are rejected without truncation.
		String emoji = "😀";
		assertThat(AccountInput.registration(body("Test User", "a@example.com", emoji.repeat(128))).password())
				.isEqualTo(emoji.repeat(128));
		assertRejected(body("Test User", "a@example.com", emoji.repeat(129)), AuthError.PASSWORD_LENGTH, "password");
	}

	@Test
	void passwordBoundariesAre15And128CodePoints() {
		assertRejected(body("Test User", "a@example.com", "x".repeat(14)), AuthError.PASSWORD_LENGTH, "password");
		assertThat(AccountInput.registration(body("Test User", "a@example.com", "x".repeat(15)))).isNotNull();
		assertThat(AccountInput.registration(body("Test User", "a@example.com", "x".repeat(128)))).isNotNull();
		assertRejected(body("Test User", "a@example.com", "x".repeat(129)), AuthError.PASSWORD_LENGTH, "password");
		// Whitespace counts and is kept: 14 letters plus a trailing space is 15.
		assertThat(AccountInput.registration(body("Test User", "a@example.com", "x".repeat(14) + " ")).password())
				.endsWith(" ");
	}

	@Test
	void noCompositionRulesApply() {
		assertThat(AccountInput.registration(body("Test User", "a@example.com", "all lowercase words here")))
				.isNotNull();
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "   ", "plainaddress", "@example.com", "user@", "user@localhost", "user name@example.com",
			"user@exa mple.com", "user@-example.com", "üser@example.com", "user@example..com" })
	void invalidEmailsAreRejected(String email) {
		assertRejected(body("Test User", email, PASSWORD), AuthError.INVALID_EMAIL, "email");
	}

	@Test
	void emailLengthLimitsApply() {
		String local64 = "a".repeat(64);
		assertThat(AccountInput.registration(body("Test User", local64 + "@example.com", PASSWORD))).isNotNull();
		assertRejected(body("Test User", "a" + local64 + "@example.com", PASSWORD), AuthError.INVALID_EMAIL, "email");
		String longDomain = ("a".repeat(60) + ".").repeat(4) + "com"; // 247 characters
		assertRejected(body("Test User", "abcdefgh@" + longDomain, PASSWORD), AuthError.INVALID_EMAIL, "email");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "   ", "Test\u0000User", "Test\nUser", "Test\u0085User" })
	void invalidFullNamesAreRejected(String fullName) {
		assertRejected(body(fullName, "a@example.com", PASSWORD), AuthError.INVALID_FULL_NAME, "fullName");
	}

	@Test
	void fullNameAllowsTurkishLettersUpTo100CodePoints() {
		assertThat(AccountInput.registration(body("Şükrü Çağlayan Öztürk", "a@example.com", PASSWORD)).fullName())
				.isEqualTo("Şükrü Çağlayan Öztürk");
		assertThat(AccountInput.registration(body("ğ".repeat(100), "a@example.com", PASSWORD))).isNotNull();
		assertRejected(body("ğ".repeat(101), "a@example.com", PASSWORD), AuthError.INVALID_FULL_NAME, "fullName");
	}

	@ParameterizedTest
	@ValueSource(strings = { "role", "accountStatus", "userId", "passwordConfirmation" })
	void extraFieldsSuchAsAClientRoleAreRejected(String field) {
		Map<String, Object> body = body("Test User", "a@example.com", PASSWORD);
		body.put(field, "ADMIN");
		assertRejected(body, AuthError.INVALID_REQUEST, null);
	}

	@Test
	void missingOrNonTextFieldsAreRejected() {
		Map<String, Object> missing = body("Test User", "a@example.com", PASSWORD);
		missing.remove("password");
		assertRejected(missing, AuthError.INVALID_REQUEST, "password");
		Map<String, Object> number = body("Test User", "a@example.com", PASSWORD);
		number.put("email", 42);
		assertRejected(number, AuthError.INVALID_REQUEST, "email");
		assertThatThrownBy(() -> AccountInput.registration(null)).isInstanceOf(AuthException.class);
	}

	@Test
	void unpairedSurrogatesAreRejected() {
		assertRejected(body("Test User", "a@example.com", "x".repeat(20) + "\uD800"), AuthError.INVALID_REQUEST,
				"password");
	}

	@Test
	void loginRequiresOnlyPresenceAndNormalizes() {
		var login = AccountInput.login(new HashMap<>(Map.of("email", " User@Example.com ", "password", "şifre")));
		assertThat(login.email()).isEqualTo("user@example.com");
		assertThat(login.password()).isEqualTo("şifre");
		assertThat(login.toString()).doesNotContain("user@example.com").doesNotContain("şifre");
		assertThatThrownBy(() -> AccountInput.login(new HashMap<>(Map.of("email", " ", "password", "x"))))
				.isInstanceOf(AuthException.class);
		assertThatThrownBy(() -> AccountInput.login(new HashMap<>(Map.of("email", "a@b.co", "password", ""))))
				.isInstanceOf(AuthException.class);
		assertThatThrownBy(() -> AccountInput.login(new HashMap<>(Map.of("email", "a@b.co", "password", "x",
				"role", "ADMIN")))).isInstanceOf(AuthException.class);
	}

	@Test
	void registrationToStringRedactsCredentials() {
		var registration = AccountInput.registration(body("Test User", "a@example.com", PASSWORD));
		assertThat(registration.toString()).doesNotContain(PASSWORD).doesNotContain("a@example.com");
	}

	private static void assertRejected(Map<String, Object> body, AuthError error, String field) {
		assertThatThrownBy(() -> AccountInput.registration(body)).isInstanceOfSatisfying(AuthException.class,
				failure -> {
					assertThat(failure.error).isEqualTo(error);
					assertThat(failure.field).isEqualTo(field);
				});
	}

	private static Map<String, Object> body(String fullName, String email, String password) {
		Map<String, Object> body = new HashMap<>();
		body.put("fullName", fullName);
		body.put("email", email);
		body.put("password", password);
		return body;
	}
}
