package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.pharmassist.backend.auth.AuthRateLimitRepository.State;
import com.pharmassist.backend.auth.AuthRateLimiter.Step;

/** SCRUM-132: HMAC subjects and the window/block admission rule of the persistent rate limits. */
class RateLimitTest {

	private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");

	@Test
	void hasherRequiresAValidKeyAndNeverEchoesIt() {
		String shortKey = key(31);
		assertThatThrownBy(() -> new RateLimitSubjectHasher("")).hasMessageContaining("is required");
		assertThatThrownBy(() -> new RateLimitSubjectHasher("  ")).hasMessageContaining("is required");
		assertThatThrownBy(() -> new RateLimitSubjectHasher("not base64!")).hasMessageContaining("standard Base64")
				.hasMessageNotContaining("not base64!");
		assertThatThrownBy(() -> new RateLimitSubjectHasher(shortKey)).hasMessageContaining("at least 32 bytes")
				.hasMessageNotContaining(shortKey);
		String valid = key(32);
		assertThat(new RateLimitSubjectHasher(valid).toString()).doesNotContain(valid);
	}

	@ParameterizedTest
	@ValueSource(ints = { 32, 48, 64 })
	void randomKeysOfAtLeast32BytesAreAcceptedInEveryProfile(int bytes) {
		String encoded = key(bytes);
		byte[] decoded = RateLimitKeyPolicy.decode(encoded);
		assertThat(decoded).isEqualTo(Base64.getDecoder().decode(encoded));
		assertThat(new RateLimitSubjectHasher(encoded).hash(RateLimitScope.LOGIN_IP, "192.0.2.1")).hasSize(32);
	}

	@Test
	void exactly16DistinctByteValuesIsTheLowestAcceptedDiversity() {
		assertThat(new RateLimitSubjectHasher(encode(cycle(32, 16))).toString()).contains("redacted");
	}

	@ParameterizedTest
	@MethodSource("lowDiversityKeys")
	void lowDiversityOrPatternedKeysAreRejectedWithoutExposingThem(byte[] raw) {
		String encoded = encode(raw);
		assertThatThrownBy(() -> new RateLimitSubjectHasher(encoded)).isInstanceOf(RateLimitKeyPolicy.InvalidKey.class)
				.hasMessage(RateLimitKeyPolicy.VARIABLE + " must be generated from a secure random source")
				.hasNoCause();
	}

	@Test
	void malformedKeysDoNotKeepTheDecoderMessageAsCause() {
		assertThatThrownBy(() -> RateLimitKeyPolicy.decode("replace-with-base64-of-32-random-bytes"))
				.hasMessage(RateLimitKeyPolicy.VARIABLE + " must be standard Base64").hasNoCause();
	}

	static Stream<byte[]> lowDiversityKeys() {
		byte[] patterned = new byte[32];
		for (int index = 0; index < patterned.length; index++) {
			patterned[index] = (byte) (index % 8);
		}
		byte[] repeatedText = "abababababababababababababababab".getBytes(StandardCharsets.US_ASCII);
		return Stream.of(new byte[32], new byte[64], patterned, repeatedText, cycle(32, 15), cycle(64, 15));
	}

	/** {@code length} bytes cycling through {@code distinct} values. */
	private static byte[] cycle(int length, int distinct) {
		byte[] key = new byte[length];
		for (int index = 0; index < length; index++) {
			key[index] = (byte) (index % distinct * 17);
		}
		return key;
	}

	private static String encode(byte[] raw) {
		return Base64.getEncoder().encodeToString(raw);
	}

	@Test
	void subjectsAreKeyedDomainSeparatedHmacValues() {
		RateLimitSubjectHasher hasher = new RateLimitSubjectHasher(key(32));
		byte[] email = hasher.hash(RateLimitScope.LOGIN_ACCOUNT, "patient@example.com");
		assertThat(email).hasSize(32);
		assertThat(hasher.hash(RateLimitScope.LOGIN_ACCOUNT, "patient@example.com")).isEqualTo(email);
		assertThat(hasher.hash(RateLimitScope.LOGIN_IP, "patient@example.com")).isNotEqualTo(email);
		assertThat(new RateLimitSubjectHasher(key(32)).hash(RateLimitScope.LOGIN_ACCOUNT, "patient@example.com"))
				.isNotEqualTo(email);
		assertThat(new String(email, StandardCharsets.ISO_8859_1)).doesNotContain("patient");
	}

	@ParameterizedTest
	@EnumSource(RateLimitScope.class)
	void attemptsUpToTheLimitAreAdmittedAndTheNextOneStartsA15MinuteBlock(RateLimitScope scope) {
		State state = new State(NOW, 0, null);
		for (int attempt = 1; attempt <= scope.maxAttempts; attempt++) {
			Step step = AuthRateLimiter.admit(scope, state, NOW.plusSeconds(attempt));
			assertThat(step.admitted()).isTrue();
			state = step.state();
			assertThat(state.attempts()).isEqualTo(attempt);
		}
		Step blocked = AuthRateLimiter.admit(scope, state, NOW.plusSeconds(60));
		assertThat(blocked.admitted()).isFalse();
		assertThat(blocked.state().blockedUntil()).isEqualTo(NOW.plusSeconds(60).plus(Duration.ofMinutes(15)));
	}

	@Test
	void aRunningBlockRejectsWithoutCountingAndEndsAfter15Minutes() {
		Instant blockedUntil = NOW.plus(Duration.ofMinutes(15));
		State blocked = new State(NOW.minus(Duration.ofMinutes(5)), 5, blockedUntil);
		Step during = AuthRateLimiter.admit(RateLimitScope.LOGIN_ACCOUNT, blocked, blockedUntil.minusNanos(1_000));
		assertThat(during.admitted()).isFalse();
		assertThat(during.changed()).isFalse();
		Step after = AuthRateLimiter.admit(RateLimitScope.LOGIN_ACCOUNT, blocked, blockedUntil);
		assertThat(after.admitted()).isTrue();
		assertThat(after.state()).isEqualTo(new State(blockedUntil, 1, null));
	}

	@Test
	void anExpiredWindowStartsAgain() {
		State old = new State(NOW.minus(Duration.ofMinutes(15)), 4, null);
		assertThat(AuthRateLimiter.admit(RateLimitScope.LOGIN_ACCOUNT, old, NOW).state()).isEqualTo(new State(NOW, 1, null));
		State recent = new State(NOW.minus(Duration.ofMinutes(14)), 4, null);
		assertThat(AuthRateLimiter.admit(RateLimitScope.LOGIN_ACCOUNT, recent, NOW).state().attempts()).isEqualTo(5);
	}

	@Test
	void retryAfterIsRoundedUpToWholeSeconds() {
		assertThat(AuthRateLimiter.secondsUntil(NOW, NOW.plusMillis(1))).isEqualTo(1);
		assertThat(AuthRateLimiter.secondsUntil(NOW, NOW.plus(Duration.ofMinutes(15)))).isEqualTo(900);
		assertThat(AuthRateLimiter.secondsUntil(NOW, NOW.minusSeconds(5))).isEqualTo(1);
	}

	static String key(int bytes) {
		byte[] key = new byte[bytes];
		new SecureRandom().nextBytes(key);
		return Base64.getEncoder().encodeToString(key);
	}
}
