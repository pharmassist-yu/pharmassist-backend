package com.pharmassist.backend.auth;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TcknKeyPolicyTest {

    // Deterministic test-only keys. Never use in deployment.
    private static final String ENCRYPTION = key(1, 32);
    private static final String LOOKUP = key(33, 32);
    private static final String RATE_LIMIT = key(65, 32);

    private static String key(int start, int length) {
        byte[] bytes = new byte[length];

        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (start + i);
        }

        return Base64.getEncoder().encodeToString(bytes);
    }

    private static String paddedKey(String encoded, int length) {
        byte[] bytes = Base64.getDecoder().decode(encoded);

        return Base64.getEncoder().encodeToString(
                Arrays.copyOf(bytes, length));
    }

    @Test
    void acceptsIndependentValidKeys() {
        assertDoesNotThrow(() ->
                TcknKeyPolicy.validate(
                        ENCRYPTION, LOOKUP, RATE_LIMIT));
    }

    @Test
    void rejectsMissingEncryptionKey() {
        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        null, LOOKUP, RATE_LIMIT));
    }

    @Test
    void rejectsMissingLookupKey() {
        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        ENCRYPTION, null, RATE_LIMIT));
    }

    @Test
    void rejectsMissingRateLimitKey() {
        assertThrows(RateLimitKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        ENCRYPTION, LOOKUP, null));
    }

    @Test
    void rejectsBlankKeys() {
        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        " ", LOOKUP, RATE_LIMIT));

        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        ENCRYPTION, "", RATE_LIMIT));
    }

    @Test
    void rejectsMalformedBase64() {
        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        "invalid!!!", LOOKUP, RATE_LIMIT));

        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        ENCRYPTION, "invalid!!!", RATE_LIMIT));
    }

    @Test
    void rejectsShortKeys() {
        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        key(1, 31), LOOKUP, RATE_LIMIT));

        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        ENCRYPTION, key(33, 31), RATE_LIMIT));
    }

    @Test
    void rejectsOversizedTcknKeys() {
        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        key(1, 33), LOOKUP, RATE_LIMIT));

        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        ENCRYPTION, key(33, 33), RATE_LIMIT));
    }

    @Test
    void rejectsObviouslyWeakKeys() {
        String weak = Base64.getEncoder()
                .encodeToString(new byte[32]);

        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        weak, LOOKUP, RATE_LIMIT));

        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        ENCRYPTION, weak, RATE_LIMIT));
    }

    @Test
    void rejectsIdenticalEncryptionAndLookupKeys() {
        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        ENCRYPTION, ENCRYPTION, RATE_LIMIT));
    }

    @Test
    void rejectsEncryptionKeyReusedForRateLimiting() {
        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        ENCRYPTION, LOOKUP, ENCRYPTION));
    }

    @Test
    void rejectsLookupKeyReusedForRateLimiting() {
        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        ENCRYPTION, LOOKUP, LOOKUP));
    }

    @Test
    void rejectsEquivalentZeroPaddedRateLimitKeys() {
        for (int length : new int[] {33, 48, 64}) {
            assertThrows(TcknKeyPolicy.InvalidKey.class,
                    () -> TcknKeyPolicy.validate(
                            ENCRYPTION, LOOKUP,
                            paddedKey(LOOKUP, length)));

            assertThrows(TcknKeyPolicy.InvalidKey.class,
                    () -> TcknKeyPolicy.validate(
                            ENCRYPTION, LOOKUP,
                            paddedKey(ENCRYPTION, length)));
        }
    }

    @Test
    void rejectsLookupEquivalentToHashedLongRateLimitKey()
            throws NoSuchAlgorithmException {

        String longRateLimitKey = key(65, 80);

        String normalized = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(
                        Base64.getDecoder().decode(longRateLimitKey)));

        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        ENCRYPTION, normalized, longRateLimitKey));
    }

    @Test
    void rejectsEncryptionEquivalentToHashedLongRateLimitKey()
            throws NoSuchAlgorithmException {

        String longRateLimitKey = key(65, 80);

        String normalized = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(
                        Base64.getDecoder().decode(longRateLimitKey)));

        assertThrows(TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        normalized, LOOKUP, longRateLimitKey));
    }

    @Test
    void acceptsIndependentLongerRateLimitKey() {
        assertDoesNotThrow(() ->
                TcknKeyPolicy.validate(
                        ENCRYPTION, LOOKUP, key(65, 64)));
    }

    @Test
    void malformedKeyErrorDoesNotExposeInput() {
        String sensitive = "synthetic-secret-marker!!!";

        var failure = assertThrows(
                TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        sensitive, LOOKUP, RATE_LIMIT));

        assertFalse(failure.getMessage().contains(sensitive));
        assertNull(failure.getCause());
    }

    @Test
    void reusedKeyErrorDoesNotExposeKeys() {
        var failure = assertThrows(
                TcknKeyPolicy.InvalidKey.class,
                () -> TcknKeyPolicy.validate(
                        ENCRYPTION, LOOKUP, LOOKUP));

        assertFalse(failure.getMessage().contains(ENCRYPTION));
        assertFalse(failure.getMessage().contains(LOOKUP));
        assertNull(failure.getCause());
    }

    @Test
    void createsUsableCryptoAfterClearingTemporaryKeys() {
        var crypto = TcknKeyPolicy.createCrypto(
                ENCRYPTION, LOOKUP, RATE_LIMIT);

        // Artificial checksum fixture.
        String synthetic = "10000000146";

        var encrypted = crypto.encrypt(42L, synthetic);

        assertEquals(27, encrypted.ciphertext().length);
        assertEquals(12, encrypted.nonce().length);

        assertArrayEquals(
                crypto.lookupHash(synthetic),
                TcknKeyPolicy.createCrypto(
                        ENCRYPTION, LOOKUP, RATE_LIMIT)
                        .lookupHash(synthetic));
    }
}
