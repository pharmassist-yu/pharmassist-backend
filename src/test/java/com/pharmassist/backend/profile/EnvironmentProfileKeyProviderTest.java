package com.pharmassist.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.pharmassist.backend.auth.RateLimitKeyPolicy;
import com.pharmassist.backend.auth.TcknKeyPolicy;

class EnvironmentProfileKeyProviderTest {
	private static final SecureRandom RANDOM = new SecureRandom();
	private final String kek = randomKey();
	private final ApplicationContextRunner context = new ApplicationContextRunner()
			.withUserConfiguration(ProfileConfiguration.class);

	static String randomKey() {
		byte[] key = new byte[32];
		RANDOM.nextBytes(key);
		return Base64.getEncoder().encodeToString(key);
	}

	private static byte[] dek() {
		byte[] key = new byte[32];
		RANDOM.nextBytes(key);
		return key;
	}

	@Test
	void wrapsWithAFreshIvAndRecoversTheExactKey() throws Exception {
		var keys = EnvironmentProfileKeyProvider.fromEnvironment(kek);
		byte[] dek = dek();
		byte[] first = keys.wrap(dek);
		byte[] second = keys.wrap(dek);
		assertThat(first).hasSize(61).startsWith((byte) 1).isNotEqualTo(second);
		assertThat(keys.unwrap(first)).isEqualTo(dek).isNotSameAs(dek);
		assertThat(keys.unwrap(second)).isEqualTo(dek);
		assertThat(keys.toString()).doesNotContain(kek);
	}

	@Test
	void anotherKekTamperingAndForeignFormatsAreRejected() throws Exception {
		var keys = EnvironmentProfileKeyProvider.fromEnvironment(kek);
		byte[] wrapped = keys.wrap(dek());
		assertThatThrownBy(() -> EnvironmentProfileKeyProvider.fromEnvironment(randomKey()).unwrap(wrapped))
				.isInstanceOf(GeneralSecurityException.class);
		for (int i = 0; i < wrapped.length; i++) {
			byte[] tampered = wrapped.clone();
			tampered[i] ^= 1;
			assertThatThrownBy(() -> keys.unwrap(tampered)).isInstanceOf(GeneralSecurityException.class);
		}
		for (byte[] invalid : new byte[][] {null, new byte[0], Arrays.copyOf(wrapped, 60), Arrays.copyOf(wrapped, 62)}) {
			assertThatThrownBy(() -> keys.unwrap(invalid)).isInstanceOf(GeneralSecurityException.class);
		}
		for (byte[] invalid : new byte[][] {null, new byte[16], new byte[33]}) {
			assertThatThrownBy(() -> keys.wrap(invalid)).isInstanceOf(GeneralSecurityException.class);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"", " ", "not base64!", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
			"MDEyMzQ1Njc4OWFiY2RlZg==", "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="})
	void missingShortOrLowEntropyKeysFailWithoutEchoingTheValue(String value) {
		assertThatThrownBy(() -> EnvironmentProfileKeyProvider.fromEnvironment(value))
				.isInstanceOf(EnvironmentProfileKeyProvider.InvalidKey.class)
				.hasMessageStartingWith(EnvironmentProfileKeyProvider.VARIABLE)
				.satisfies(failure -> assertThat(failure.getMessage()).doesNotContain(value.isBlank() ? "\u0000" : value));
		assertThatThrownBy(() -> EnvironmentProfileKeyProvider.fromEnvironment(null))
				.isInstanceOf(EnvironmentProfileKeyProvider.InvalidKey.class);
	}

	@Test
	void reusedTcknOrRateLimitKeysAreRejected() {
		assertThatThrownBy(() -> EnvironmentProfileKeyProvider.fromEnvironment(kek, randomKey(), kek))
				.isInstanceOf(EnvironmentProfileKeyProvider.InvalidKey.class).hasMessageNotContaining(kek);
		assertThat(EnvironmentProfileKeyProvider.fromEnvironment(kek, randomKey(), null, "raw-secret")).isNotNull();
	}

	@Test
	void restoresASyntheticEnvelopeWithTheBackedUpKey(@TempDir Path backup) throws Exception {
		var encryption = ProfileEncryptionServiceTest.encryption(EnvironmentProfileKeyProvider.fromEnvironment(kek));
		var binding = new ProfileEncryptionService.Binding(7, "personal", UUID.randomUUID(), 1);
		byte[] sealed = encryption.seal(binding, Map.of("sex", "FEMALE"));
		assertThat(new String(sealed, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("FEMALE");
		// These files only contain ephemeral fixture data. Production keys are backed up separately.
		Path envelopeBackup = Files.write(backup.resolve("profile.enc"), sealed);
		Path keyBackup = Files.writeString(backup.resolve("synthetic-key"), kek);
		var restored = ProfileEncryptionServiceTest.encryption(
				EnvironmentProfileKeyProvider.fromEnvironment(Files.readString(keyBackup)));
		assertThat(restored.open(binding, Files.readAllBytes(envelopeBackup), Map.class))
				.containsEntry("sex", "FEMALE");
		var other = ProfileEncryptionServiceTest.encryption(EnvironmentProfileKeyProvider.fromEnvironment(randomKey()));
		assertThatThrownBy(() -> other.open(binding, sealed, Map.class)).isInstanceOf(ProfileStorageException.class);
	}

	@Test
	void beanExistsOnlyWhenConfiguredAndInvalidConfigurationStopsStartup() {
		context.run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(ProfileKeyProvider.class)
				.hasSingleBean(ProfileDemographicsService.SexValues.class));
		context.withPropertyValues(EnvironmentProfileKeyProvider.VARIABLE + "=" + kek)
				.run(app -> assertThat(app).hasNotFailed().hasSingleBean(ProfileKeyProvider.class));
		context.withPropertyValues(EnvironmentProfileKeyProvider.VARIABLE + "=short").run(app -> assertThat(app).hasFailed());
		context.withPropertyValues(EnvironmentProfileKeyProvider.VARIABLE + "=").run(app -> assertThat(app).hasFailed());
		for (String shared : new String[] {TcknKeyPolicy.ENCRYPTION_VARIABLE, TcknKeyPolicy.LOOKUP_VARIABLE, RateLimitKeyPolicy.VARIABLE}) {
			context.withPropertyValues(EnvironmentProfileKeyProvider.VARIABLE + "=" + kek, shared + "=" + kek)
					.run(app -> assertThat(app).hasFailed());
		}
	}

	@Test
	void sexPolicyIsTheApprovedCodeSet() {
		assertThat(new ProfileConfiguration().profileSexValues().allowed()).containsExactlyInAnyOrder("FEMALE", "MALE");
	}
}
