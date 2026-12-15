package com.pharmassist.backend.auth;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;
import com.pharmassist.backend.auth.TcknRateLimitRepository.State;

import static org.junit.jupiter.api.Assertions.*;

@IsolatedDatabaseTest
class TcknRateLimitIntegrationTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TcknRateLimiter limiter;

    @Autowired
    private TcknRateLimitRepository repository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private Clock clock;

    private final List<Long> accounts = new ArrayList<>();

    private long createAccount() {
        String email = "rate-limit-" + UUID.randomUUID()
                + "@example.invalid";

        jdbc.update("""
                INSERT INTO user_account (
                    email, full_name, password_hash, role
                ) VALUES (?, 'Synthetic Patient', ?, 'PATIENT')
                """,
                email,
                "$argon2id$v=19$m=19456,t=2,p=1$c3ludGhldGlj$c3ludGhldGlj");

        long accountId = jdbc.queryForObject("""
                SELECT account_id
                FROM user_account
                WHERE email = ?
                """, Long.class, email);

        accounts.add(accountId);
        return accountId;
    }

    @AfterEach
    void removeSyntheticAccounts() {
        for (long accountId : accounts) {
            jdbc.update("""
                    DELETE FROM patient_tckn
                    WHERE account_id = ?
                    """, accountId);

            jdbc.update("""
                    DELETE FROM tckn_rate_limit
                    WHERE account_id = ?
                    """, accountId);

            jdbc.update("""
                    DELETE FROM user_account
                    WHERE account_id = ?
                    """, accountId);
        }
    }

    private State readState(long accountId) {
        return jdbc.queryForObject("""
                SELECT window_started_at,
                       attempt_count,
                       blocked_until
                FROM tckn_rate_limit
                WHERE account_id = ?
                """,
                (row, index) -> {
                    LocalDateTime blockedUntil = row.getObject(
                            "blocked_until", LocalDateTime.class);

                    return new State(
                            AuthTime.fromDb(row.getObject(
                                    "window_started_at",
                                    LocalDateTime.class)),
                            row.getInt("attempt_count"),
                            blockedUntil == null
                                    ? null
                                    : AuthTime.fromDb(blockedUntil));
                },
                accountId);
    }

    private int countRows(long accountId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM tckn_rate_limit
                WHERE account_id = ?
                """, Integer.class, accountId);
    }

    private void seedState(long accountId, State state) {
        jdbc.update("""
                INSERT INTO tckn_rate_limit (
                    account_id,
                    window_started_at,
                    attempt_count,
                    blocked_until
                ) VALUES (?, ?, ?, ?)
                """,
                accountId,
                AuthTime.toDb(state.windowStartedAt()),
                state.attempts(),
                state.blockedUntil() == null
                        ? null
                        : AuthTime.toDb(state.blockedUntil()));
    }

    private TcknRateLimiter at(Instant now) {
        return new TcknRateLimiter(
                repository,
                Clock.fixed(now, ZoneOffset.UTC),
                transactionManager);
    }

    private void exhaust(long accountId) {
        for (int attempt = 0; attempt < 5; attempt++) {
            limiter.acquire(accountId);
        }
    }

    @Test
    void persistsLimitAndDoesNotExtendActiveBlock() {
        long accountId = createAccount();

        exhaust(accountId);

        State blocked = readState(accountId);

        assertEquals(5, blocked.attempts());
        assertNotNull(blocked.blockedUntil());

        for (int attempt = 0; attempt < 3; attempt++) {
            AuthException failure = assertThrows(
                    AuthException.class,
                    () -> limiter.acquire(accountId));

            assertEquals(AuthError.RATE_LIMITED, failure.error);
            assertTrue(failure.retryAfterSeconds >= 1);
            assertTrue(failure.retryAfterSeconds <= 900);
        }

        assertEquals(blocked, readState(accountId));

        // A new limiter instance must observe the same persisted block.
        var anotherInstance = at(AuthTime.micros(clock.instant()));

        AuthException failure = assertThrows(
                AuthException.class,
                () -> anotherInstance.acquire(accountId));

        assertEquals(AuthError.RATE_LIMITED, failure.error);
        assertEquals(blocked, readState(accountId));
    }

    @Test
    void limitsAreIndependentForDifferentAccounts() {
        long firstAccount = createAccount();
        long secondAccount = createAccount();

        exhaust(firstAccount);

        AuthException failure = assertThrows(
                AuthException.class,
                () -> limiter.acquire(firstAccount));

        assertEquals(AuthError.RATE_LIMITED, failure.error);

        assertDoesNotThrow(
                () -> limiter.acquire(secondAccount));

        assertEquals(5, readState(firstAccount).attempts());
        assertEquals(1, readState(secondAccount).attempts());
        assertNull(readState(secondAccount).blockedUntil());
    }

    @Test
    void expiredBlockAllowsAnotherAttempt() {
        long accountId = createAccount();

        Instant now = AuthTime.micros(clock.instant())
                .plusSeconds(3600);

        seedState(accountId,
                new State(now.minusSeconds(900), 5, now));

        at(now).acquire(accountId);

        assertEquals(
                new State(now, 1, null),
                readState(accountId));
    }

    @Test
    void expiredWindowResetsPersistedCounter() {
        long accountId = createAccount();

        Instant now = AuthTime.micros(clock.instant())
                .plusSeconds(3600);

        seedState(accountId,
                new State(now.minusSeconds(900), 3, null));

        at(now).acquire(accountId);

        assertEquals(
                new State(now, 1, null),
                readState(accountId));
    }

    @Test
    void registrationRollbackDoesNotRefundAttempt() {
        long accountId = createAccount();

        TransactionTemplate registration =
                new TransactionTemplate(transactionManager);

        registration.executeWithoutResult(status -> {
            limiter.acquire(accountId);

            jdbc.update("""
                    INSERT INTO patient_tckn (
                        account_id, tckn_encrypted,
                        tckn_lookup_hash, encryption_nonce,
                        key_version
                    ) VALUES (?, ?, ?, ?, ?)
                    """,
                    accountId,
                    new byte[27],
                    new byte[32],
                    new byte[12],
                    1);

            status.setRollbackOnly();
        });

        int storedIdentifiers = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM patient_tckn
                WHERE account_id = ?
                """, Integer.class, accountId);

        assertEquals(0, storedIdentifiers);
        assertEquals(1, readState(accountId).attempts());
    }

    @Test
    void concurrentAttemptsCannotExceedAccountLimit()
            throws Exception {

        long accountId = createAccount();

        int requests = 10;

        var executor = Executors.newFixedThreadPool(requests);

        CountDownLatch ready = new CountDownLatch(requests);
        CountDownLatch start = new CountDownLatch(1);

        List<Future<Boolean>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < requests; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();

                    if (!start.await(15, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                                "Concurrency start timeout");
                    }

                    try {
                        limiter.acquire(accountId);
                        return true;
                    }
                    catch (AuthException failure) {
                        assertEquals(
                                AuthError.RATE_LIMITED,
                                failure.error);

                        assertTrue(failure.retryAfterSeconds > 0);

                        return false;
                    }
                }));
            }

            assertTrue(ready.await(15, TimeUnit.SECONDS));

            start.countDown();

            int admitted = 0;
            int rejected = 0;

            for (Future<Boolean> future : futures) {
                if (future.get(60, TimeUnit.SECONDS)) {
                    admitted++;
                }
                else {
                    rejected++;
                }
            }

            assertEquals(5, admitted);
            assertEquals(5, rejected);
            assertEquals(1, countRows(accountId));

            State stored = readState(accountId);

            assertEquals(5, stored.attempts());
            assertNotNull(stored.blockedUntil());
        }
        finally {
            start.countDown();
            executor.shutdownNow();

            assertTrue(
                    executor.awaitTermination(
                            60, TimeUnit.SECONDS));
        }
    }

    @Test
    void cleanupPreservesActiveWindowsAndBlocks() {
        long expiredWindow = createAccount();
        long expiredBlock = createAccount();
        long activeWindow = createAccount();
        long activeBlock = createAccount();

        Instant now = AuthTime.micros(clock.instant());

        seedState(expiredWindow,
                new State(now.minusSeconds(1800), 2, null));

        seedState(expiredBlock,
                new State(
                        now.minusSeconds(1800),
                        5,
                        now.minusSeconds(60)));

        seedState(activeWindow,
                new State(now.minusSeconds(60), 2, null));

        seedState(activeBlock,
                new State(
                        now.minusSeconds(1000),
                        5,
                        now.plusSeconds(600)));

        limiter.deleteExpiredWindows();

        assertEquals(0, countRows(expiredWindow));
        assertEquals(0, countRows(expiredBlock));

        assertEquals(1, countRows(activeWindow));
        assertEquals(1, countRows(activeBlock));

        assertEquals(2, readState(activeWindow).attempts());
        assertEquals(5, readState(activeBlock).attempts());
    }
}
