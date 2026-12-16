package com.pharmassist.backend.auth;

import java.util.UUID;

import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@IsolatedDatabaseTest
@Transactional
class TcknSchemaTest {

    @Autowired
    private JdbcTemplate jdbc;

    private static final String INSERT_TCKN = """
            INSERT INTO patient_tckn (
                account_id, tckn_encrypted, tckn_lookup_hash,
                encryption_nonce, key_version
            ) VALUES (?, ?, ?, ?, ?)
            """;

    private long createAccount() {
        String email = "synthetic-" + UUID.randomUUID()
                + "@example.invalid";

        jdbc.update("""
                INSERT INTO user_account (
                    email, full_name, password_hash, role
                ) VALUES (?, 'Synthetic Patient', ?, 'PATIENT')
                """,
                email,
                "$argon2id$v=19$m=19456,t=2,p=1$c3ludGhldGlj$c3ludGhldGlj");

        return jdbc.queryForObject("""
                SELECT account_id FROM user_account
                WHERE email = ?
                """, Long.class, email);
    }

    private byte[] lookupHash(int marker) {
        byte[] hash = new byte[32];
        hash[0] = (byte) marker;
        return hash;
    }

    private void insertTckn(long accountId, int marker) {
        jdbc.update(INSERT_TCKN,
                accountId,
                new byte[27],
                lookupHash(marker),
                new byte[12],
                1);
    }

    @Test
    void acceptsTcknStorageRecord() {
        long accountId = createAccount();
        insertTckn(accountId, 1);

        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM patient_tckn
                WHERE account_id = ?
                """, Integer.class, accountId));
    }

    @Test
    void rejectsSecondTcknForSameAccount() {
        long accountId = createAccount();
        insertTckn(accountId, 1);

        assertThrows(DuplicateKeyException.class,
                () -> insertTckn(accountId, 2));
    }

    @Test
    void rejectsSameLookupHashForDifferentAccounts() {
        long firstAccount = createAccount();
        long secondAccount = createAccount();

        insertTckn(firstAccount, 1);

        assertThrows(DuplicateKeyException.class,
                () -> insertTckn(secondAccount, 1));
    }

    @Test
    void inactiveAccountRetainsTcknUniqueness() {
        long firstAccount = createAccount();
        long secondAccount = createAccount();

        insertTckn(firstAccount, 1);

        jdbc.update("""
                UPDATE user_account
                SET account_status = 'INACTIVE',
                    deactivated_at = UTC_TIMESTAMP(6)
                WHERE account_id = ?
                """, firstAccount);

        assertThrows(DuplicateKeyException.class,
                () -> insertTckn(secondAccount, 1));

        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM patient_tckn
                WHERE account_id = ?
                """, Integer.class, firstAccount));
    }

    @Test
    void rejectsUnknownAccount() {
        assertThrows(DataAccessException.class,
                () -> insertTckn(Long.MAX_VALUE, 1));
    }

    @Test
    void rejectsInvalidCiphertextLength() {
        long accountId = createAccount();

        assertThrows(DataAccessException.class,
                () -> jdbc.update(INSERT_TCKN,
                        accountId, new byte[26],
                        lookupHash(1), new byte[12], 1));
    }

    @Test
    void rejectsInvalidKeyVersion() {
        long accountId = createAccount();

        assertThrows(DataAccessException.class,
                () -> jdbc.update(INSERT_TCKN,
                        accountId, new byte[27],
                        lookupHash(1), new byte[12], 0));
    }

    @Test
    void rejectsNegativeRateLimitCounter() {
        long accountId = createAccount();

        assertThrows(DataAccessException.class,
                () -> jdbc.update("""
                        INSERT INTO tckn_rate_limit (
                            account_id, window_started_at,
                            attempt_count
                        ) VALUES (?, UTC_TIMESTAMP(6), -1)
                        """, accountId));
    }

    @Test
    void preventsDeletionOfAccountWithRetainedTckn() {
        long accountId = createAccount();
        insertTckn(accountId, 1);

        assertThrows(DataAccessException.class,
                () -> jdbc.update("""
                        DELETE FROM user_account
                        WHERE account_id = ?
                        """, accountId));
    }
}
