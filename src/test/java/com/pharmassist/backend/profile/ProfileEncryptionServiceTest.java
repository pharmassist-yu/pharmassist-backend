package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileRecords.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import com.pharmassist.backend.profile.DemographicsInput.Demographics;
import com.pharmassist.backend.profile.MedicationInput.*;
import com.pharmassist.backend.profile.ProfileEncryptionService.Binding;

public class ProfileEncryptionServiceTest {
	private final Binding binding = new Binding(17, "DEMOGRAPHICS", UUID.randomUUID(), 1);
	private final Demographics sample = new Demographics(LocalDate.of(1991, 12, 17), "synthetic-marker", null, false);
	private final ProfileEncryptionService service = encryption(new TestKeys());

	static ProfileEncryptionService encryption(ProfileKeyProvider... providers) {
		var factory = new StaticListableBeanFactory();
		for (int i = 0; i < providers.length; i++) factory.addBean("keys" + i, providers[i]);
		return new ProfileEncryptionService(factory.getBeanProvider(ProfileKeyProvider.class));
	}

	/** Ephemeral test KEK only. Never a Spring component. */
	public static class TestKeys implements ProfileKeyProvider {
		private final byte[] kek = new byte[32];
		TestKeys() { new SecureRandom().nextBytes(kek); }

		private byte[] apply(int mode, byte[] key) throws GeneralSecurityException {
			Cipher cipher = Cipher.getInstance("AESWrap");
			cipher.init(mode, new SecretKeySpec(kek, "AES"));
			return cipher.doFinal(key);
		}
		public byte[] wrap(byte[] key) throws GeneralSecurityException { return apply(Cipher.ENCRYPT_MODE, key); }
		public byte[] unwrap(byte[] key) throws GeneralSecurityException { return apply(Cipher.DECRYPT_MODE, key); }
	}

	@Test
	void unreadableNewKeyIsRejectedBeforeStorageAndRecoveredBytesAreCleared() throws Exception {
		var keys = mock(ProfileKeyProvider.class);
		byte[] wrong = new byte[32];
		Arrays.fill(wrong, (byte) 7);
		when(keys.wrap(any())).thenReturn(new byte[]{1, 2, 3});
		when(keys.unwrap(any())).thenReturn(wrong);
		assertThatThrownBy(() -> encryption(keys).seal(binding, sample)).hasMessage("UNAVAILABLE").hasNoCause();
		assertThat(wrong).containsOnly((byte) 0);
	}

	@Test
	void rotationSupportsRestoreUntilTheRetiredVersionIsRevoked() {
		// Test-only versioned provider. No application key material or provider configuration.
		class RotatingKeys implements ProfileKeyProvider {
			final TestKeys[] versions = {new TestKeys(), new TestKeys()};
			int active;
			public byte[] wrap(byte[] key) throws GeneralSecurityException {
				byte[] bytes = versions[active].wrap(key);
				return java.nio.ByteBuffer.allocate(bytes.length + 1).put((byte) active).put(bytes).array();
			}
			public byte[] unwrap(byte[] bytes) throws GeneralSecurityException {
				int index = bytes[0];
				if (index < 0 || index >= versions.length || versions[index] == null) throw new GeneralSecurityException();
				return versions[index].unwrap(Arrays.copyOfRange(bytes, 1, bytes.length));
			}
		}
		var provider = new RotatingKeys();
		byte[] backup = encryption(provider).seal(binding, sample);
		var entryBinding = new Binding(17, "ENTRY/ACTIVE", UUID.randomUUID(), 1);
		var entry = new ActiveAllergy(12);
		byte[] legacy = encryption(provider).seal(entryBinding, entry);
		provider.active = 1;
		var restored = encryption(provider);
		assertThat(restored.open(binding, backup, Demographics.class)).isEqualTo(sample);
		byte[] current = restored.seal(binding, sample);
		var listBinding = new Binding(17, "LIST/ACTIVE", new UUID(0, 0), 2);
		var manifest = new Manifest(Status.PRESENT, java.util.Map.of(entryBinding.entry(), 1L));
		byte[] newManifest = restored.seal(listBinding, manifest);
		assertThat(restored.open(listBinding, newManifest, Manifest.class)).isEqualTo(manifest);
		assertThat(restored.open(entryBinding, legacy, ActiveAllergy.class)).isEqualTo(entry);
		provider.versions[0] = null;
		assertThatThrownBy(() -> restored.open(entryBinding, legacy, ActiveAllergy.class)).hasMessage("UNAVAILABLE");
		assertThatThrownBy(() -> restored.open(binding, backup, Demographics.class)).hasMessage("UNAVAILABLE");
		assertThat(restored.open(binding, current, Demographics.class)).isEqualTo(sample);
	}

	@Test
	void independentlySealedAndAuthenticated() {
		byte[] first = service.seal(binding, sample);
		byte[] other = service.seal(binding, sample);
		assertThat(first).isNotEqualTo(other);
		assertThat(Arrays.copyOfRange(first, 3, 43)).isNotEqualTo(Arrays.copyOfRange(other, 3, 43));
		assertThat(new String(first, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("synthetic-marker", "1991");
		assertThat(service.open(binding, first, Demographics.class)).isEqualTo(sample);
		assertThatThrownBy(() -> encryption(new TestKeys()).open(binding, first, Demographics.class))
				.isInstanceOf(ProfileStorageException.class).hasNoCause();
	}

	@Test
	void rejectsSubstitutionOfAccountRecordPurposeOrVersion() {
		byte[] bytes = service.seal(binding, sample);
		for (Binding wrong : List.of(new Binding(18, binding.purpose(), binding.entry(), 1),
				new Binding(17, "OTHER", binding.entry(), 1), new Binding(17, binding.purpose(), UUID.randomUUID(), 1),
				new Binding(17, binding.purpose(), binding.entry(), 2))) {
			assertThatThrownBy(() -> service.open(wrong, bytes, Demographics.class)).hasMessage("CORRUPT").hasNoCause();
		}
	}

	@Test
	void rejectsModifiedHeaderKeyIvCiphertextAndTag() {
		byte[] bytes = service.seal(binding, sample);
		for (int offset : new int[] {0, 1, 3, 43, 55, bytes.length - 1}) {
			byte[] altered = bytes.clone();
			altered[offset] ^= 1;
			assertThatThrownBy(() -> service.open(binding, altered, Demographics.class))
					.isInstanceOf(ProfileStorageException.class).hasNoCause();
		}
		assertThatThrownBy(() -> service.open(binding, new byte[0], Demographics.class)).hasMessage("CORRUPT");
	}

	@Test
	void missingOrAmbiguousProviderFailsClosed() {
		for (var unavailable : List.of(encryption(), encryption(new TestKeys(), new TestKeys()))) {
			assertThatThrownBy(() -> unavailable.seal(binding, sample)).hasMessage("UNAVAILABLE");
			byte[] bytes = service.seal(binding, sample);
			assertThatThrownBy(() -> unavailable.open(binding, bytes, Demographics.class)).hasMessage("UNAVAILABLE");
		}
	}

	@Test
	void providerErrorsAndKeysNeverEscape() throws Exception {
		var keys = mock(ProfileKeyProvider.class);
		when(keys.wrap(any())).thenThrow(new GeneralSecurityException("synthetic-key-and-data"));
		assertThatThrownBy(() -> encryption(keys).seal(binding, sample)).hasMessage("UNAVAILABLE").hasNoCause();
		var key = org.mockito.ArgumentCaptor.forClass(byte[].class);
		verify(keys).wrap(key.capture());
		assertThat(key.getValue()).containsOnly((byte) 0).hasSize(32);
	}

	@Test
	void allRecordKindsAndManifestRoundTripWithoutLosingPrecision() {
		for (Item item : List.of(new Condition(11), new ActiveAllergy(12), new ExcipientAllergy(12),
				new Medication(13, 42, new Dosage(new BigDecimal("0.123"), 1, FrequencyType.REGULAR, 2, 1, IntervalUnit.DAY)))) {
			var entry = new Entry(UUID.randomUUID(), 1, item);
			var snapshot = new Snapshot(item.kind(), 2, Status.PRESENT, List.of(entry));
			byte[] bytes = service.seal(binding, item);
			assertThat((Object) service.open(binding, bytes, item.kind().type)).isEqualTo(item);
			snapshot.verify(service.open(binding, service.seal(binding, snapshot.manifest()), Manifest.class));
			assertThat(snapshot.toString()).isEqualTo("Snapshot[redacted]");
			assertThat(item.toString()).isEqualTo("[redacted]");
		}
	}

	@Test
	void listRejectsMissingMembersInvalidDeclarationsWrongTypeAndDuplicates() {
		Entry a = new Entry(UUID.randomUUID(), 1, new Condition(3));
		Entry b = new Entry(UUID.randomUUID(), 1, new Condition(3));
		var one = new Snapshot(Kind.CONDITION, 1, Status.PRESENT, List.of(a));
		var other = new Snapshot(Kind.CONDITION, 1, Status.PRESENT, List.of(b));
		assertThatThrownBy(() -> one.verify(other.manifest())).hasMessage("CORRUPT");
		assertThatThrownBy(() -> new Snapshot(Kind.CONDITION, 1, Status.PRESENT, List.of())).hasMessage("INVALID_STATE");
		assertThatThrownBy(() -> new Snapshot(Kind.CONDITION, 1, Status.NONE_REPORTED, List.of(a))).hasMessage("INVALID_STATE");
		assertThatThrownBy(() -> new Snapshot(Kind.ACTIVE, 1, Status.PRESENT, List.of(a))).hasMessage("INVALID_STATE");
		assertThatThrownBy(() -> new Snapshot(Kind.CONDITION, 1, Status.PRESENT, List.of(a, b))).hasMessage("DUPLICATE");
	}
}
