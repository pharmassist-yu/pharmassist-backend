package com.pharmassist.backend.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Parameterized access to encrypted TCKN registration records.
 *
 * No plaintext TCKN enters this repository.
 * No method returns a stored identifier or lookup hash.
 */
@Repository
class TcknRepository implements TcknRegistrationStatus {

    private final JdbcTemplate jdbc;

    TcknRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Serializes registrations for the same account and prevents
     * concurrent account deactivation during registration.
     *
     * Must be called inside the registration transaction.
     */
    boolean lockActivePatient(long accountId) {
        requireTransaction();

        return jdbc.query("""
                SELECT account_id
                FROM user_account
                WHERE account_id = ?
                  AND role = 'PATIENT'
                  AND account_status = 'ACTIVE'
                FOR UPDATE
                """,
                result -> {
                    return result.next();
                },
                accountId);
    }

    /**
     * Registration status for the authenticated account.
     */
    @Override
    public boolean isRegistered(long accountId) {
        if (accountId <= 0) return false;
        Integer exists = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1
                    FROM patient_tckn
                    WHERE account_id = ?
                )
                """,
                Integer.class,
                accountId);

        return Integer.valueOf(1).equals(exists);
    }

    /**
     * Supports idempotent registration without reading or returning
     * the stored identifier or its lookup hash.
     */
    boolean matchesRegisteredIdentifier(
            long accountId,
            byte[] lookupHash) {

        requireTransaction();
        requireLookupHash(lookupHash);

        Integer exists = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1
                    FROM patient_tckn
                    WHERE account_id = ?
                      AND tckn_lookup_hash = ?
                )
                """,
                Integer.class,
                accountId,
                lookupHash);

        return Integer.valueOf(1).equals(exists);
    }

    /**
     * Inserts one immutable account-to-TCKN registration.
     *
     * The primary key protects account uniqueness.
     * The unique lookup hash protects identifier uniqueness across
     * all accounts, including inactive accounts.
     *
     * Duplicate keys are handled by the service after rollback.
     */
    void insert(
            long accountId,
            TcknCrypto.EncryptedTckn encrypted,
            byte[] lookupHash) {

        requireTransaction();
        requireLookupHash(lookupHash);

        if (accountId <= 0 || encrypted == null) {
            throw new IllegalArgumentException(
                    "Invalid TCKN storage record");
        }

        byte[] ciphertext = encrypted.ciphertext();
        byte[] nonce = encrypted.nonce();

        if (ciphertext.length != 27
                || nonce.length != 12
                || encrypted.keyVersion() != TcknCrypto.KEY_VERSION) {

            throw new IllegalArgumentException(
                    "Invalid TCKN storage record");
        }

        int inserted = jdbc.update("""
                INSERT INTO patient_tckn (
                    account_id,
                    tckn_encrypted,
                    tckn_lookup_hash,
                    encryption_nonce,
                    key_version
                ) VALUES (?, ?, ?, ?, ?)
                """,
                accountId,
                ciphertext,
                lookupHash,
                nonce,
                encrypted.keyVersion());

        if (inserted != 1) {
            throw new IllegalStateException(
                    "TCKN registration insert failed");
        }
    }

    private static void requireLookupHash(byte[] lookupHash) {
        if (lookupHash == null || lookupHash.length != 32) {
            throw new IllegalArgumentException(
                    "Invalid TCKN lookup hash");
        }
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager
                .isActualTransactionActive()
                || TransactionSynchronizationManager
                        .isCurrentTransactionReadOnly()) {

            throw new IllegalStateException(
                    "TCKN registration requires a write transaction");
        }
    }
}
