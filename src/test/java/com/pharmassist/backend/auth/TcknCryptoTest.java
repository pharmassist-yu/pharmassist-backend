package com.pharmassist.backend.auth;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HexFormat;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TcknCryptoTest {

    // Synthetic checksum fixtures and test-only keys.
    private static final String TCKN = "10000000146";
    private static final String OTHER_TCKN = "19000000088";
    private static final long ACCOUNT_ID = 42L;

    private final byte[] encryptionKey = testKey(1);
    private final byte[] lookupKey = testKey(33);

    private final TcknCrypto crypto =
            new TcknCrypto(encryptionKey, lookupKey);

    private static byte[] testKey(int start) {
        byte[] key = new byte[32];

        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) (start + i);
        }

        return key;
    }

    // Independent test-only decryption.
    private byte[] decrypt(
            long accountId,
            int keyVersion,
            byte[] ciphertext,
            byte[] nonce) throws GeneralSecurityException {

        byte[] domain = "pharmassist:tckn:encryption"
                .getBytes(StandardCharsets.UTF_8);

        byte[] aad = ByteBuffer.allocate(
                        domain.length + 1 + Long.BYTES + Integer.BYTES)
                .put(domain)
                .put((byte) 0)
                .putLong(accountId)
                .putInt(keyVersion)
                .array();

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");

        cipher.init(
                Cipher.DECRYPT_MODE,
                new SecretKeySpec(encryptionKey, "AES"),
                new GCMParameterSpec(128, nonce));

        cipher.updateAAD(aad);

        return cipher.doFinal(ciphertext);
    }

    @Test
    void encryptsAndDecryptsSuccessfully()
            throws GeneralSecurityException {

        var encrypted = crypto.encrypt(ACCOUNT_ID, TCKN);

        assertArrayEquals(
                TCKN.getBytes(StandardCharsets.US_ASCII),
                decrypt(
                        ACCOUNT_ID,
                        encrypted.keyVersion(),
                        encrypted.ciphertext(),
                        encrypted.nonce()));
    }

    @Test
    void producesExpectedStorageLengths() {
        var encrypted = crypto.encrypt(ACCOUNT_ID, TCKN);

        assertEquals(27, encrypted.ciphertext().length);
        assertEquals(12, encrypted.nonce().length);
        assertEquals(1, encrypted.keyVersion());
        assertEquals(32, crypto.lookupHash(TCKN).length);
    }

    @Test
    void repeatedEncryptionUsesDifferentNonces() {
        var first = crypto.encrypt(ACCOUNT_ID, TCKN);
        var second = crypto.encrypt(ACCOUNT_ID, TCKN);

        assertFalse(Arrays.equals(first.nonce(), second.nonce()));
        assertFalse(Arrays.equals(
                first.ciphertext(), second.ciphertext()));
    }

    @Test
    void lookupHashIsDeterministic() {
        assertArrayEquals(
                crypto.lookupHash(TCKN),
                crypto.lookupHash(TCKN));
    }

    @Test
    void differentIdentifiersProduceDifferentLookupHashes() {
        assertFalse(Arrays.equals(
                crypto.lookupHash(TCKN),
                crypto.lookupHash(OTHER_TCKN)));
    }

    @Test
    void matchesIndependentHmacReferenceValue() {
        byte[] expected = HexFormat.of().parseHex(
                "1bc08c06a793d315a50ec45003fa3f3e7f5d7ca0b71c533993ff4a44928403ed");

        assertArrayEquals(expected, crypto.lookupHash(TCKN));
    }

    @Test
    void differentLookupKeysProduceDifferentHashes() {
        var otherCrypto =
                new TcknCrypto(encryptionKey, testKey(65));

        assertFalse(Arrays.equals(
                crypto.lookupHash(TCKN),
                otherCrypto.lookupHash(TCKN)));
    }

    @Test
    void rejectsTamperedCiphertext() {
        var encrypted = crypto.encrypt(ACCOUNT_ID, TCKN);
        byte[] tampered = encrypted.ciphertext();

        tampered[0] ^= 1;

        assertThrows(AEADBadTagException.class,
                () -> decrypt(
                        ACCOUNT_ID,
                        encrypted.keyVersion(),
                        tampered,
                        encrypted.nonce()));
    }

    @Test
    void rejectsTamperedNonce() {
        var encrypted = crypto.encrypt(ACCOUNT_ID, TCKN);
        byte[] tampered = encrypted.nonce();

        tampered[0] ^= 1;

        assertThrows(AEADBadTagException.class,
                () -> decrypt(
                        ACCOUNT_ID,
                        encrypted.keyVersion(),
                        encrypted.ciphertext(),
                        tampered));
    }

    @Test
    void ciphertextIsBoundToAccount() {
        var encrypted = crypto.encrypt(ACCOUNT_ID, TCKN);

        assertThrows(AEADBadTagException.class,
                () -> decrypt(
                        ACCOUNT_ID + 1,
                        encrypted.keyVersion(),
                        encrypted.ciphertext(),
                        encrypted.nonce()));
    }

    @Test
    void ciphertextIsBoundToKeyVersion() {
        var encrypted = crypto.encrypt(ACCOUNT_ID, TCKN);

        assertThrows(AEADBadTagException.class,
                () -> decrypt(
                        ACCOUNT_ID,
                        encrypted.keyVersion() + 1,
                        encrypted.ciphertext(),
                        encrypted.nonce()));
    }

    @Test
    void rejectsInvalidKeyLengthsAndNullKeys() {
        assertThrows(IllegalArgumentException.class,
                () -> new TcknCrypto(new byte[16], lookupKey));

        assertThrows(IllegalArgumentException.class,
                () -> new TcknCrypto(encryptionKey, new byte[16]));

        assertThrows(IllegalArgumentException.class,
                () -> new TcknCrypto(null, lookupKey));

        assertThrows(IllegalArgumentException.class,
                () -> new TcknCrypto(encryptionKey, null));
    }

    @Test
    void rejectsIdenticalEncryptionAndLookupKeys() {
        assertThrows(IllegalArgumentException.class,
                () -> new TcknCrypto(
                        encryptionKey, encryptionKey.clone()));
    }

    @Test
    void rejectsInvalidTckn() {
        assertThrows(IllegalArgumentException.class,
                () -> crypto.encrypt(ACCOUNT_ID, "invalid"));

        assertThrows(IllegalArgumentException.class,
                () -> crypto.lookupHash("invalid"));
    }

    @Test
    void rejectsInvalidAccountId() {
        assertThrows(IllegalArgumentException.class,
                () -> crypto.encrypt(0, TCKN));

        assertThrows(IllegalArgumentException.class,
                () -> crypto.encrypt(-1, TCKN));
    }

    @Test
    void encryptedRecordReturnsDefensiveCopies() {
        var encrypted = crypto.encrypt(ACCOUNT_ID, TCKN);

        byte[] originalCiphertext = encrypted.ciphertext();
        byte[] originalNonce = encrypted.nonce();

        byte[] ciphertextCopy = encrypted.ciphertext();
        byte[] nonceCopy = encrypted.nonce();

        ciphertextCopy[0] ^= 1;
        nonceCopy[0] ^= 1;

        assertArrayEquals(
                originalCiphertext, encrypted.ciphertext());

        assertArrayEquals(
                originalNonce, encrypted.nonce());
    }

    @Test
    void stringRepresentationsRedactSensitiveData() {
        var encrypted = crypto.encrypt(ACCOUNT_ID, TCKN);

        assertEquals(
                "TcknCrypto[keys redacted]",
                crypto.toString());

        assertEquals(
                "EncryptedTckn[data redacted]",
                encrypted.toString());
    }
}
