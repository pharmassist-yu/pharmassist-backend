package com.pharmassist.backend.auth;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;

/**
 * Shared validation policy for TCKN cryptographic keys.
 * No default keys and no secret-bearing error messages.
 */
public final class TcknKeyPolicy {

    public static final String ENCRYPTION_VARIABLE =
            "PHARMASSIST_TCKN_ENCRYPTION_KEY";

    public static final String LOOKUP_VARIABLE =
            "PHARMASSIST_TCKN_LOOKUP_HMAC_KEY";

    private static final int KEY_BYTES = 32;
    private static final int MIN_DISTINCT_BYTES = 16;

    private TcknKeyPolicy() {
    }

    public static void validate(
            String encryption,
            String lookup,
            String rateLimit) {

        try (Keys keys = decode(encryption, lookup, rateLimit)) {
            // Validation completed by decode.
        }
    }

    static TcknCrypto createCrypto(
            String encryption,
            String lookup,
            String rateLimit) {

        try (Keys keys = decode(encryption, lookup, rateLimit)) {
            return new TcknCrypto(keys.encryption(), keys.lookup());
        }
    }

    private static Keys decode(
            String encryption,
            String lookup,
            String rateLimit) {

        byte[] encryptionBytes = null;
        byte[] lookupBytes = null;
        byte[] rateLimitBytes = null;

        boolean valid = false;

        try {
            encryptionBytes =
                    decodeKey(ENCRYPTION_VARIABLE, encryption);

            lookupBytes =
                    decodeKey(LOOKUP_VARIABLE, lookup);

            rateLimitBytes =
                    RateLimitKeyPolicy.decode(rateLimit);

            if (MessageDigest.isEqual(encryptionBytes, lookupBytes)
                    || matchesRateLimitKey(encryptionBytes, rateLimitBytes)
                    || matchesRateLimitKey(lookupBytes, rateLimitBytes)) {

                throw new InvalidKey(
                        "TCKN and rate-limit keys must be independent");
            }

            Keys keys = new Keys(encryptionBytes, lookupBytes);
            valid = true;
            return keys;
        }
        finally {
            clear(rateLimitBytes);

            if (!valid) {
                clear(encryptionBytes);
                clear(lookupBytes);
            }
        }
    }

    private static byte[] decodeKey(String variable, String encoded) {
        if (encoded == null || encoded.isBlank()) {
            throw new InvalidKey(variable + " is required");
        }

        byte[] decoded;

        try {
            decoded = Base64.getDecoder().decode(encoded);
        }
        catch (IllegalArgumentException malformed) {
            throw new InvalidKey(
                    variable + " must be standard Base64");
        }

        boolean valid = false;

        try {
            if (decoded.length != KEY_BYTES) {
                throw new InvalidKey(
                        variable + " must decode to exactly 32 bytes");
            }

            if (distinctValues(decoded) < MIN_DISTINCT_BYTES) {
                throw new InvalidKey(
                        variable + " must use secure random key material");
            }

            valid = true;
            return decoded;
        }
        finally {
            if (!valid) {
                clear(decoded);
            }
        }
    }

    private static boolean matchesRateLimitKey(
            byte[] tcknKey, byte[] rateLimitKey) {

        if (MessageDigest.isEqual(tcknKey, rateLimitKey)) {
            return true;
        }

        // HMAC-SHA256 pads short keys to its 64-byte block size.
        // Reject equivalent keys with trailing zero bytes.
        if (rateLimitKey.length <= 64) {
            byte[] first = Arrays.copyOf(tcknKey, 64);
            byte[] second = Arrays.copyOf(rateLimitKey, 64);

            try {
                return MessageDigest.isEqual(first, second);
            }
            finally {
                clear(first);
                clear(second);
            }
        }

        // HMAC-SHA256 normalizes keys longer than 64 bytes
        // by hashing them before use.
        byte[] normalized = null;

        try {
            normalized = MessageDigest.getInstance("SHA-256")
                    .digest(rateLimitKey);

            return MessageDigest.isEqual(tcknKey, normalized);
        }
        catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(
                    "SHA-256 is not available");
        }
        finally {
            clear(normalized);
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

    private static void clear(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private record Keys(
            byte[] encryption,
            byte[] lookup) implements AutoCloseable {

        @Override
        public void close() {
            clear(encryption);
            clear(lookup);
        }

        @Override
        public String toString() {
            return "TcknKeys[redacted]";
        }
    }

    public static final class InvalidKey extends IllegalStateException {

        private InvalidKey(String message) {
            super(message);
        }
    }
}
