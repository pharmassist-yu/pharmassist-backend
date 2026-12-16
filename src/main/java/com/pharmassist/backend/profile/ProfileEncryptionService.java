package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileStorageException.Reason.CORRUPT;
import static com.pharmassist.backend.profile.ProfileStorageException.Reason.UNAVAILABLE;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

@Component
final class ProfileEncryptionService {
	private static final byte FORMAT = 1;
	private static final int KEY_BYTES = 32, IV_BYTES = 12, TAG_BYTES = 16;
	private static final byte[] DOMAIN = "pharmassist/health-profile".getBytes(StandardCharsets.US_ASCII);
	private final SecureRandom random = new SecureRandom();
	private final ObjectProvider<ProfileKeyProvider> providers;
	private final JsonMapper mapper = JsonMapper.builder().build();

	ProfileEncryptionService(ObjectProvider<ProfileKeyProvider> providers) {
		this.providers = providers;
	}

	// Empty profile reads must fail closed too, even though they have no DEK to unwrap.
	ProfileKeyProvider requireProvider() {
		try {
			var provider = ProfileConfiguration.soleProvider(providers);
			if (provider != null) return provider;
		}
		catch (RuntimeException failure) {
			throw new ProfileStorageException(UNAVAILABLE);
		}
		throw new ProfileStorageException(UNAVAILABLE);
	}

	// Stable storage identifiers, independent of enum declaration order and Java class names.
	record Binding(long owner, String purpose, UUID entry, long version) {
		byte[] aad() {
			byte[] label = purpose.getBytes(StandardCharsets.US_ASCII);
			return ByteBuffer.allocate(DOMAIN.length + 1 + 32 + label.length)
					.put(DOMAIN).put(FORMAT).putLong(owner).putLong(entry.getMostSignificantBits())
					.putLong(entry.getLeastSignificantBits()).putLong(version).put(label).array();
		}
	}

	/** Binary format: version, unsigned 16-bit wrapped-key length, wrapped key, IV, ciphertext and tag. */
	byte[] seal(Binding binding, Object value) {
		byte[] key = new byte[KEY_BYTES];
		byte[] clear = null;
		try {
			ProfileKeyProvider provider = requireProvider();
			random.nextBytes(key);
			byte[] iv = new byte[IV_BYTES];
			random.nextBytes(iv);
			byte[] wrapped = verifiedWrap(provider, key);
			clear = mapper.writeValueAsBytes(value);
			byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, binding, key, iv).doFinal(clear);
			return ByteBuffer.allocate(3 + wrapped.length + IV_BYTES + encrypted.length)
					.put(FORMAT).putShort((short) wrapped.length).put(wrapped).put(iv).put(encrypted).array();
		}
		catch (GeneralSecurityException | RuntimeException failure) {
			throw new ProfileStorageException(UNAVAILABLE);
		}
		finally {
			Arrays.fill(key, (byte) 0);
			if (clear != null) Arrays.fill(clear, (byte) 0);
		}
	}

	// Verify the active KEK can recover each fresh DEK before a write can supersede saved data.
	private static byte[] verifiedWrap(ProfileKeyProvider provider, byte[] key) throws GeneralSecurityException {
		byte[] input = key.clone();
		byte[] recovered = null;
		try {
			byte[] wrapped = provider.wrap(input);
			if (wrapped == null || wrapped.length == 0 || wrapped.length > 65535 || wrapped == input
					|| java.security.MessageDigest.isEqual(key, wrapped)) throw new ProfileStorageException(UNAVAILABLE);
			recovered = provider.unwrap(wrapped.clone());
			if (!java.security.MessageDigest.isEqual(key, recovered)) throw new ProfileStorageException(UNAVAILABLE);
			return wrapped;
		}
		finally {
			Arrays.fill(input, (byte) 0);
			if (recovered != null) Arrays.fill(recovered, (byte) 0);
		}
	}

	<T> T open(Binding binding, byte[] envelope, Class<T> type) {
		if (envelope == null || envelope.length < 3 + IV_BYTES + TAG_BYTES || envelope[0] != FORMAT) {
			throw new ProfileStorageException(CORRUPT);
		}
		ByteBuffer input = ByteBuffer.wrap(envelope);
		input.get();
		int size = Short.toUnsignedInt(input.getShort());
		if (size == 0 || size > input.remaining() - IV_BYTES - TAG_BYTES) {
			throw new ProfileStorageException(CORRUPT);
		}
		byte[] wrapped = new byte[size];
		byte[] iv = new byte[IV_BYTES];
		input.get(wrapped).get(iv);
		byte[] key = null;
		byte[] clear = null;
		try {
			ProfileKeyProvider provider = requireProvider();
			key = provider.unwrap(wrapped);
			if (key == null || key.length != KEY_BYTES) throw new ProfileStorageException(UNAVAILABLE);
			clear = cipher(Cipher.DECRYPT_MODE, binding, key, iv)
					.doFinal(envelope, input.position(), input.remaining());
			T result = mapper.readValue(clear, type);
			if (result == null) throw new ProfileStorageException(CORRUPT);
			return result;
		}
		catch (AEADBadTagException invalid) {
			throw new ProfileStorageException(CORRUPT);
		}
		catch (GeneralSecurityException | RuntimeException failure) {
			throw new ProfileStorageException(clear == null ? UNAVAILABLE : CORRUPT);
		}
		finally {
			if (key != null) Arrays.fill(key, (byte) 0);
			if (clear != null) Arrays.fill(clear, (byte) 0);
		}
	}

	private Cipher cipher(int mode, Binding binding, byte[] key, byte[] iv) throws GeneralSecurityException {
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BYTES * 8, iv));
		cipher.updateAAD(binding.aad());
		return cipher;
	}
}
