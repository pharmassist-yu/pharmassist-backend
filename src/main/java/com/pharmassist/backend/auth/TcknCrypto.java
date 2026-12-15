package com.pharmassist.backend.auth;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts validated TCKN values and produces a keyed uniqueness index.
 * Encryption and lookup keys must remain independent.
 */
final class TcknCrypto {

    static final int KEY_VERSION = 1;

    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private static final byte[] AAD_DOMAIN =
            "pharmassist:tckn:encryption"
                    .getBytes(StandardCharsets.UTF_8);

    private static final byte[] LOOKUP_DOMAIN =
            "pharmassist:tckn:lookup"
                    .getBytes(StandardCharsets.UTF_8);

    private final SecretKeySpec encryptionKey;
    private final SecretKeySpec lookupKey;
    private final SecureRandom random = new SecureRandom();

    TcknCrypto(byte[] encryptionKey, byte[] lookupKey) {
        if (encryptionKey == null || lookupKey == null
                || encryptionKey.length != KEY_BYTES
                || lookupKey.length != KEY_BYTES) {
            throw new IllegalArgumentException(
                    "TCKN keys must contain exactly 32 bytes");
        }

        if (MessageDigest.isEqual(encryptionKey, lookupKey)) {
            throw new IllegalArgumentException(
                    "TCKN encryption and lookup keys must differ");
        }

        this.encryptionKey =
                new SecretKeySpec(encryptionKey, "AES");

        this.lookupKey =
                new SecretKeySpec(lookupKey, "HmacSHA256");
    }

    EncryptedTckn encrypt(long accountId, String tckn) {
        requireValidTckn(tckn);

        if (accountId <= 0) {
            throw new IllegalArgumentException("Invalid account");
        }

        byte[] plaintext =
                tckn.getBytes(StandardCharsets.US_ASCII);

        byte[] nonce = new byte[NONCE_BYTES];

        try {
            random.nextBytes(nonce);

            Cipher cipher =
                    Cipher.getInstance("AES/GCM/NoPadding");

            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    encryptionKey,
                    new GCMParameterSpec(TAG_BITS, nonce));

            cipher.updateAAD(aad(accountId, KEY_VERSION));

            byte[] ciphertext = cipher.doFinal(plaintext);

            return new EncryptedTckn(
                    ciphertext, nonce, KEY_VERSION);
        }
        catch (GeneralSecurityException failure) {
            throw new IllegalStateException(
                    "TCKN encryption failed");
        }
        finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    byte[] lookupHash(String tckn) {
        requireValidTckn(tckn);

        byte[] plaintext =
                tckn.getBytes(StandardCharsets.US_ASCII);

        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(lookupKey);
            mac.update(LOOKUP_DOMAIN);
            mac.update((byte) 0);

            return mac.doFinal(plaintext);
        }
        catch (GeneralSecurityException failure) {
            throw new IllegalStateException(
                    "TCKN lookup hashing failed");
        }
        finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    private static byte[] aad(long accountId, int keyVersion) {
        return ByteBuffer.allocate(
                        AAD_DOMAIN.length + 1
                                + Long.BYTES + Integer.BYTES)
                .put(AAD_DOMAIN)
                .put((byte) 0)
                .putLong(accountId)
                .putInt(keyVersion)
                .array();
    }

    private static void requireValidTckn(String tckn) {
        if (!TcknValidator.isValid(tckn)) {
            throw new IllegalArgumentException("Invalid TCKN");
        }
    }

    @Override
    public String toString() {
        return "TcknCrypto[keys redacted]";
    }

    record EncryptedTckn(
            byte[] ciphertext,
            byte[] nonce,
            int keyVersion) {

        EncryptedTckn {
            ciphertext = ciphertext.clone();
            nonce = nonce.clone();
        }

        @Override
        public byte[] ciphertext() {
            return ciphertext.clone();
        }

        @Override
        public byte[] nonce() {
            return nonce.clone();
        }

        @Override
        public String toString() {
            return "EncryptedTckn[data redacted]";
        }
    }
}
