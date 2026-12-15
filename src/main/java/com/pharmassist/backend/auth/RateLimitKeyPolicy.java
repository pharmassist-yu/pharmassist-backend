package com.pharmassist.backend.auth;

import java.util.Arrays;
import java.util.Base64;

/**
 * SCRUM-132: the single validation rule for {@code PHARMASSIST_RATE_LIMIT_HMAC_KEY}, shared by
 * {@link RateLimitSubjectHasher} (every profile) and the staging startup check. The key must be standard Base64
 * of at least 32 bytes with at least 16 distinct byte values. Failure messages are fixed strings: the value, its
 * decoded bytes and decoder messages never reach an exception or a log.
 */
public final class RateLimitKeyPolicy {

	public static final String VARIABLE = "PHARMASSIST_RATE_LIMIT_HMAC_KEY";
	static final int MIN_BYTES = 32;
	static final int MIN_DISTINCT_BYTES = 16;

	private RateLimitKeyPolicy() {
	}

	/**
	 * Decodes and validates the key. The caller owns the returned array and must zero it after use.
	 *
	 * @throws InvalidKey with a message that names only the rule that failed
	 */
	public static byte[] decode(String encoded) {
		if (encoded == null || encoded.isBlank()) {
			throw new InvalidKey(VARIABLE + " is required for authentication rate limiting");
		}
		byte[] key;
		try {
			key = Base64.getDecoder().decode(encoded);
		}
		catch (IllegalArgumentException malformed) {
			// The decoder message describes the offending input, so it is deliberately not kept as the cause.
			throw new InvalidKey(VARIABLE + " must be standard Base64");
		}
		boolean valid = false;
		try {
			if (key.length < MIN_BYTES) {
				throw new InvalidKey(VARIABLE + " must decode to at least " + MIN_BYTES + " bytes");
			}
			// Randomness cannot be proven; this rejects obviously constant or patterned keys. 32 random
			// bytes have about 30 distinct values, and fewer than 16 is practically impossible.
			if (distinctValues(key) < MIN_DISTINCT_BYTES) {
				throw new InvalidKey(VARIABLE + " must be generated from a secure random source");
			}
			valid = true;
			return key;
		}
		finally {
			if (!valid) {
				Arrays.fill(key, (byte) 0);
			}
		}
	}

	private static int distinctValues(byte[] key) {
		boolean[] seen = new boolean[256];
		int distinct = 0;
		for (byte value : key) {
			if (!seen[value & 0xFF]) {
				seen[value & 0xFF] = true;
				distinct++;
			}
		}
		return distinct;
	}

	/** A rejected key. The message never contains the key or any part of it. */
	public static final class InvalidKey extends IllegalStateException {

		private InvalidKey(String message) {
			super(message);
		}
	}
}
