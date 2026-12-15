package com.pharmassist.backend.auth;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;

import static org.junit.jupiter.api.Assertions.*;

@IsolatedDatabaseTest
class TcknServiceIntegrationTest {

    // Artificial checksum fixtures, not verified government identities.
    private static final String FIRST_TCKN = "10000000146";
    private static final String SECOND_TCKN = "19000000088";

    @Autowired
    private TcknService service;

    @Autowired
    private TcknCrypto crypto;

    @Autowired
    private JdbcTemplate jdbc;

    private final List<Long> accounts = new ArrayList<>();

    private long createAccount() {
        return createAccount("PATIENT");
    }

    private long createAccount(String role) {
        String email = "tckn-service-" + UUID.randomUUID()
                + "@example.invalid";

        jdbc.update("""
                INSERT INTO user_account (
                    email, full_name, password_hash, role
                ) VALUES (?, 'Synthetic Test Account', ?, ?)
                """,
                email,
                "$argon2id$v=19$m=19456,t=2,p=1$c3ludGhldGlj$c3ludGhldGlj",
                role);

        long accountId = jdbc.queryForObject("""
                SELECT account_id
                FROM user_account
                WHERE email = ?
                """, Long.class, email);

        accounts.add(accountId);
        return accountId;
    }

    @AfterEach
    void cleanup() {
        for (long accountId : accounts) {
            jdbc.update(
                    "DELETE FROM patient_tckn WHERE account_id = ?",
                    accountId);

            jdbc.update(
                    "DELETE FROM tckn_rate_limit WHERE account_id = ?",
                    accountId);

            jdbc.update(
                    "DELETE FROM user_account WHERE account_id = ?",
                    accountId);
        }
    }

    private void deactivate(long accountId) {
        jdbc.update("""
                UPDATE user_account
                SET account_status = 'INACTIVE',
                    deactivated_at = UTC_TIMESTAMP(6)
                WHERE account_id = ?
                """, accountId);
    }

    private int countRecords(long accountId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM patient_tckn
                WHERE account_id = ?
                """, Integer.class, accountId);
    }

    private int countAttempts(long accountId) {
        return jdbc.queryForObject("""
                SELECT attempt_count
                FROM tckn_rate_limit
                WHERE account_id = ?
                """, Integer.class, accountId);
    }

    private record Stored(
            byte[] ciphertext,
            byte[] lookupHash,
            byte[] nonce,
            int keyVersion,
            LocalDateTime registeredAt) {
    }

    private Stored readRecord(long accountId) {
        return jdbc.queryForObject("""
                SELECT tckn_encrypted,
                       tckn_lookup_hash,
                       encryption_nonce,
                       key_version,
                       registered_at
                FROM patient_tckn
                WHERE account_id = ?
                """,
                (row, index) -> new Stored(
                        row.getBytes("tckn_encrypted"),
                        row.getBytes("tckn_lookup_hash"),
                        row.getBytes("encryption_nonce"),
                        row.getInt("key_version"),
                        row.getObject(
                                "registered_at",
                                LocalDateTime.class)),
                accountId);
    }

    private void assertUnchanged(Stored before, Stored after) {
        assertArrayEquals(before.ciphertext(), after.ciphertext());
        assertArrayEquals(before.lookupHash(), after.lookupHash());
        assertArrayEquals(before.nonce(), after.nonce());
        assertEquals(before.keyVersion(), after.keyVersion());
        assertEquals(before.registeredAt(), after.registeredAt());
    }

    private AuthException assertRejected(
            AuthError expected,
            long accountId,
            String tckn) {

        AuthException failure = assertThrows(
                AuthException.class,
                () -> service.register(accountId, tckn));

        assertEquals(expected, failure.error);
        assertEquals(expected.name(), failure.getMessage());
        assertNull(failure.getCause());

        return failure;
    }

    @Test
    void validRegistrationStoresOnlyProtectedIdentifier() {
        long accountId = createAccount();

        assertFalse(service.isRegistered(accountId));

        service.register(accountId, FIRST_TCKN);

        assertTrue(service.isRegistered(accountId));
        assertEquals(1, countRecords(accountId));
        assertEquals(1, countAttempts(accountId));

        Stored stored = readRecord(accountId);

        assertEquals(27, stored.ciphertext().length);
        assertEquals(32, stored.lookupHash().length);
        assertEquals(12, stored.nonce().length);
        assertEquals(TcknCrypto.KEY_VERSION, stored.keyVersion());
        assertNotNull(stored.registeredAt());

        assertArrayEquals(
                crypto.lookupHash(FIRST_TCKN),
                stored.lookupHash());

        assertFalse(new String(
                stored.ciphertext(),
                StandardCharsets.ISO_8859_1)
                .contains(FIRST_TCKN));

        assertFalse(Arrays.equals(
                FIRST_TCKN.getBytes(StandardCharsets.US_ASCII),
                stored.lookupHash()));
    }

    @Test
    void invalidIdentifierDoesNotCreateRegistration() {
        long accountId = createAccount();

        AuthException failure = assertRejected(
                AuthError.INVALID_TCKN,
                accountId,
                "invalid-synthetic-input");

        assertEquals("tckn", failure.field);
        assertFalse(service.isRegistered(accountId));
        assertEquals(0, countRecords(accountId));
        assertEquals(1, countAttempts(accountId));
    }

    @Test
    void sameIdentifierForSameAccountIsIdempotent() {
        long accountId = createAccount();

        service.register(accountId, FIRST_TCKN);
        Stored before = readRecord(accountId);

        service.register(accountId, FIRST_TCKN);

        assertEquals(1, countRecords(accountId));
        assertEquals(2, countAttempts(accountId));
        assertUnchanged(before, readRecord(accountId));
    }

    @Test
    void differentIdentifierCannotReplaceExistingRegistration() {
        long accountId = createAccount();

        service.register(accountId, FIRST_TCKN);
        Stored before = readRecord(accountId);

        assertRejected(
                AuthError.TCKN_REGISTRATION_CONFLICT,
                accountId,
                SECOND_TCKN);

        assertEquals(1, countRecords(accountId));
        assertEquals(2, countAttempts(accountId));
        assertUnchanged(before, readRecord(accountId));
    }

    @Test
    void identifierCannotBeSharedAcrossAccounts() {
        long firstAccount = createAccount();
        long secondAccount = createAccount();

        service.register(firstAccount, FIRST_TCKN);
        Stored before = readRecord(firstAccount);

        assertRejected(
                AuthError.TCKN_REGISTRATION_CONFLICT,
                secondAccount,
                FIRST_TCKN);

        assertTrue(service.isRegistered(firstAccount));
        assertFalse(service.isRegistered(secondAccount));
        assertEquals(0, countRecords(secondAccount));
        assertEquals(1, countAttempts(secondAccount));

        assertUnchanged(before, readRecord(firstAccount));
    }

    @Test
    void inactiveAccountRetainsIdentifierOwnership() {
        long firstAccount = createAccount();
        long secondAccount = createAccount();

        service.register(firstAccount, FIRST_TCKN);
        Stored before = readRecord(firstAccount);

        deactivate(firstAccount);

        assertRejected(
                AuthError.TCKN_REGISTRATION_CONFLICT,
                secondAccount,
                FIRST_TCKN);

        assertEquals(1, countRecords(firstAccount));
        assertEquals(0, countRecords(secondAccount));
        assertUnchanged(before, readRecord(firstAccount));
    }

    @Test
    void inactivePatientCannotRegister() {
        long accountId = createAccount();

        deactivate(accountId);

        assertRejected(
                AuthError.FORBIDDEN,
                accountId,
                FIRST_TCKN);

        assertEquals(0, countRecords(accountId));
    }

    @Test
    void nonPatientAccountCannotRegister() {
        long accountId = createAccount("ADMIN");

        assertRejected(
                AuthError.FORBIDDEN,
                accountId,
                FIRST_TCKN);

        assertEquals(0, countRecords(accountId));
    }

    private String outcome(long accountId, String tckn) {
        try {
            service.register(accountId, tckn);
            return "SUCCESS";
        }
        catch (AuthException failure) {
            return failure.error.name();
        }
    }

    private List<String> concurrent(
            Callable<String> first,
            Callable<String> second) throws Exception {

        var executor = Executors.newFixedThreadPool(2);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try {
            var firstResult = executor.submit(() -> {
                ready.countDown();

                if (!start.await(15, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Start timeout");
                }

                return first.call();
            });

            var secondResult = executor.submit(() -> {
                ready.countDown();

                if (!start.await(15, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Start timeout");
                }

                return second.call();
            });

            assertTrue(ready.await(15, TimeUnit.SECONDS));
            start.countDown();

            return List.of(
                    firstResult.get(60, TimeUnit.SECONDS),
                    secondResult.get(60, TimeUnit.SECONDS));
        }
        finally {
            start.countDown();
            executor.shutdownNow();

            assertTrue(executor.awaitTermination(
                    60, TimeUnit.SECONDS));
        }
    }

    private void assertOneWinner(List<String> outcomes) {
        assertEquals(1L, outcomes.stream()
                .filter("SUCCESS"::equals).count());

        assertEquals(1L, outcomes.stream()
                .filter(AuthError.TCKN_REGISTRATION_CONFLICT
                        .name()::equals).count());
    }

    @Test
    void concurrentDuplicateAcrossAccountsHasOneWinner()
            throws Exception {

        long firstAccount = createAccount();
        long secondAccount = createAccount();

        List<String> outcomes = concurrent(
                () -> outcome(firstAccount, FIRST_TCKN),
                () -> outcome(secondAccount, FIRST_TCKN));

        assertOneWinner(outcomes);

        assertEquals(1,
                countRecords(firstAccount)
                        + countRecords(secondAccount));

        assertEquals(1, countAttempts(firstAccount));
        assertEquals(1, countAttempts(secondAccount));
    }

    @Test
    void concurrentIdenticalRegistrationIsIdempotent()
            throws Exception {

        long accountId = createAccount();

        List<String> outcomes = concurrent(
                () -> outcome(accountId, FIRST_TCKN),
                () -> outcome(accountId, FIRST_TCKN));

        assertEquals(
                List.of("SUCCESS", "SUCCESS"),
                outcomes);

        assertEquals(1, countRecords(accountId));
        assertEquals(2, countAttempts(accountId));
    }

    @Test
    void concurrentDifferentIdentifiersCannotOverwrite()
            throws Exception {

        long accountId = createAccount();

        List<String> outcomes = concurrent(
                () -> outcome(accountId, FIRST_TCKN),
                () -> outcome(accountId, SECOND_TCKN));

        assertOneWinner(outcomes);
        assertEquals(1, countRecords(accountId));
        assertEquals(2, countAttempts(accountId));

        byte[] expectedHash = crypto.lookupHash(
                outcomes.getFirst().equals("SUCCESS")
                        ? FIRST_TCKN
                        : SECOND_TCKN);

        assertArrayEquals(
                expectedHash,
                readRecord(accountId).lookupHash());
    }

    @Test
    void rateLimitPreventsRegistrationAfterFiveInvalidAttempts() {
        long accountId = createAccount();

        for (int attempt = 0; attempt < 5; attempt++) {
            assertRejected(
                    AuthError.INVALID_TCKN,
                    accountId,
                    "invalid-synthetic-input");
        }

        AuthException failure = assertRejected(
                AuthError.RATE_LIMITED,
                accountId,
                FIRST_TCKN);

        assertTrue(failure.retryAfterSeconds > 0);
        assertTrue(failure.retryAfterSeconds <= 900);

        assertEquals(5, countAttempts(accountId));
        assertEquals(0, countRecords(accountId));
        assertFalse(service.isRegistered(accountId));
    }
}
