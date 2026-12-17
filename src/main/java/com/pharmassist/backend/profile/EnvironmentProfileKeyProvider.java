package com.pharmassist.backend.profile;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Profile-only KEK read once from the runtime environment (NFR-3.2). AES-256-GCM wraps each
 * 32-byte DEK as: format byte, 12-byte IV, wrapped key and 16-byte tag. The KEK must be
 * independent of every TCKN and rate-limit key. No default, development or plaintext mode.
 */
final class EnvironmentProfileKeyProvider implements ProfileKeyProvider {
	static final String VARIABLE = "PHARMASSIST_PROFILE_KEK";

	private static final byte FORMAT = 1;
	private static final int KEY_BYTES = 32, IV_BYTES = 12, TAG_BYTES = 16, MIN_DISTINCT_BYTES = 16;
	private static final int WRAPPED_BYTES = 1 + IV_BYTES + KEY_BYTES + TAG_BYTES;
	private static final byte[] AAD = "pharmassist:profile:kek:v1".getBytes(StandardCharsets.US_ASCII);

	private final SecretKeySpec kek;
	private final SecureRandom random = new SecureRandom();

	/**
	 * @param encoded standard Base64 of 32 secure random bytes
	 * @param independent other configured secrets (Base64 or raw); none may equal the KEK
	 * @throws InvalidKey without secret material in the message
	 */
	static EnvironmentProfileKeyProvider fromEnvironment(String encoded, String... independent) {
		byte[] key = decode(encoded);
		try {
			for (String other : independent) {
				if (other != null && sameKey(key, other)) {
					throw new InvalidKey(VARIABLE + " must differ from the TCKN and rate-limit keys");
				}
			}
			return new EnvironmentProfileKeyProvider(key);
		}
		finally {
			Arrays.fill(key, (byte) 0);
		}
	}

	private EnvironmentProfileKeyProvider(byte[] key) {
		this.kek = new SecretKeySpec(key, "AES");
	}

	@Override
	public byte[] wrap(byte[] dataKey) throws GeneralSecurityException {
		if (dataKey == null || dataKey.length != KEY_BYTES) throw new GeneralSecurityException("Invalid data key");
		byte[] iv = new byte[IV_BYTES];
		random.nextBytes(iv);
		byte[] sealed = cipher(Cipher.ENCRYPT_MODE, iv).doFinal(dataKey);
		try {
			return ByteBuffer.allocate(WRAPPED_BYTES).put(FORMAT).put(iv).put(sealed).array();
		}
		finally {
			Arrays.fill(sealed, (byte) 0);
		}
	}

	@Override
	public byte[] unwrap(byte[] wrappedKey) throws GeneralSecurityException {
		if (wrappedKey == null || wrappedKey.length != WRAPPED_BYTES || wrappedKey[0] != FORMAT) {
			throw new AEADBadTagException("Unsupported wrapped key");
		}
		byte[] iv = Arrays.copyOfRange(wrappedKey, 1, 1 + IV_BYTES);
		byte[] key = cipher(Cipher.DECRYPT_MODE, iv).doFinal(wrappedKey, 1 + IV_BYTES, KEY_BYTES + TAG_BYTES);
		if (key.length != KEY_BYTES) {
			Arrays.fill(key, (byte) 0);
			throw new AEADBadTagException("Invalid wrapped key");
		}
		return key;
	}

	private Cipher cipher(int mode, byte[] iv) throws GeneralSecurityException {
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(mode, kek, new GCMParameterSpec(TAG_BYTES * 8, iv));
		cipher.updateAAD(AAD);
		return cipher;
	}

	private static byte[] decode(String encoded) {
		if (encoded == null || encoded.isBlank()) throw new InvalidKey(VARIABLE + " is required");
		byte[] key;
		try {
			key = Base64.getDecoder().decode(encoded);
		}
		catch (IllegalArgumentException malformed) {
			throw new InvalidKey(VARIABLE + " must be standard Base64");
		}
		if (key.length != KEY_BYTES || distinct(key) < MIN_DISTINCT_BYTES) {
			Arrays.fill(key, (byte) 0);
			throw new InvalidKey(VARIABLE + " must decode to 32 secure random bytes");
		}
		return key;
	}

	private static boolean sameKey(byte[] key, String other) {
		byte[] raw = other.getBytes(StandardCharsets.UTF_8);
		byte[] decoded = null;
		try {
			decoded = Base64.getDecoder().decode(other);
		}
		catch (IllegalArgumentException notBase64) {
			// Compare the raw value only.
		}
		try {
			return MessageDigest.isEqual(key, raw) || decoded != null && MessageDigest.isEqual(key, decoded);
		}
		finally {
			Arrays.fill(raw, (byte) 0);
			if (decoded != null) Arrays.fill(decoded, (byte) 0);
		}
	}

	private static int distinct(byte[] key) {
		boolean[] seen = new boolean[256];
		int count = 0;
		for (byte value : key) {
			if (!seen[value & 0xFF]) {
				seen[value & 0xFF] = true;
				count++;
			}
		}
		return count;
	}

	@Override public String toString() { return "ProfileKek[redacted]"; }

	static final class InvalidKey extends IllegalStateException {
		private InvalidKey(String message) {
			super(message);
		}
	}
}
