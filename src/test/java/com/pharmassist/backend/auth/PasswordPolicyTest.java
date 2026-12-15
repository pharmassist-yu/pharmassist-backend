package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** SCRUM-132 / AUTH-04: the bundled blocklist and context checks; no composition rules. */
class PasswordPolicyTest {

	private final PasswordPolicy policy = new PasswordPolicy();

	@Test
	void bundledBlocklistLoads() {
		assertThat(policy.size()).isGreaterThan(50);
	}

	@ParameterizedTest
	@ValueSource(strings = { "123456789012345", "PasswordPassword", "QWERTYUIOPASDFG", "Example Password 2026",
			"ŞİFREŞİFREŞİFRE", "şifreşifreşifre", "correct horse battery staple" })
	void blocklistedPasswordsAreRejectedCaseInsensitivelyAfterNormalization(String password) {
		assertThat(policy.isBlocked(AccountInput.normalizePassword(password), "user@example.com")).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "aaaaaaaaaaaaaaa", "               ", "ğğğğğğğğğğğğğğğğ" })
	void aSingleRepeatedCharacterIsRejected(String password) {
		assertThat(policy.isBlocked(password, "user@example.com")).isTrue();
	}

	@Test
	void theAccountEmailIsRejectedAsPassword() {
		assertThat(policy.isBlocked("Long.Patient@Example.com", "long.patient@example.com")).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "mavi bisiklet ve kırmızı kapı", "Example Password 2027", "all lowercase words here" })
	void uncommonPassphrasesAreAccepted(String password) {
		assertThat(policy.isBlocked(AccountInput.normalizePassword(password), "user@example.com")).isFalse();
	}
}
