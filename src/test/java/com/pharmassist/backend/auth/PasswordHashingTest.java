package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

/** NFR-3.3 / AUTH-02: Argon2id with the approved parameters, independent random salts and encoded output. */
class PasswordHashingTest {

	private final PasswordEncoder encoder = new SecurityConfiguration().passwordEncoder();

	@Test
	void encodesArgon2idWithTheApprovedParameters() {
		String hash = encoder.encode("mavi bisiklet ve kırmızı kapı");
		assertThat(hash).startsWith("$argon2id$v=19$m=19456,t=2,p=1$").hasSizeLessThanOrEqualTo(255);
		String[] parts = hash.split("\\$");
		assertThat(Base64.getDecoder().decode(pad(parts[4]))).hasSize(16);
		assertThat(Base64.getDecoder().decode(pad(parts[5]))).hasSize(32);
	}

	@Test
	void identicalPasswordsGetDifferentSaltsAndHashes() {
		String password = "aynı parola iki kez kullanıldı";
		String first = encoder.encode(password);
		String second = encoder.encode(password);
		assertThat(first).isNotEqualTo(second);
		assertThat(first.split("\\$")[4]).isNotEqualTo(second.split("\\$")[4]);
		assertThat(first).doesNotContain(password);
	}

	@Test
	void verifiesWithMatchesOnly() {
		String password = "Çiçekli şifre ğüöı İŞ cümlesi";
		String hash = encoder.encode(password);
		assertThat(encoder.matches(password, hash)).isTrue();
		assertThat(encoder.matches(password + " ", hash)).isFalse();
		assertThat(encoder.matches("çiçekli şifre ğüöı iş cümlesi", hash)).isFalse();
		// The NFC form of a decomposed input verifies against the hash of the composed form.
		String decomposed = "Çiçekli şifre ğüöı İŞ cümlesi";
		assertThat(encoder.matches(AccountInput.normalizePassword(decomposed), hash)).isTrue();
		assertThat(encoder.matches(decomposed, hash)).isFalse();
	}

	private static String pad(String unpadded) {
		return unpadded + "=".repeat((4 - unpadded.length() % 4) % 4);
	}
}
