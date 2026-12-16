package com.pharmassist.backend.auth;

import java.util.Arrays;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Registers one immutable TCKN association for an active patient.
 *
 * Account IDs must originate from the authenticated server session,
 * never from request-body account identifiers.
 */
@Service
class TcknService {

    private static final int LOCK_ATTEMPTS = 3;

    private final TcknRepository repository;
    private final TcknCrypto crypto;
    private final TcknRateLimiter rateLimiter;

    private final TransactionTemplate registrationTransaction;

    TcknService(
            TcknRepository repository,
            TcknCrypto crypto,
            TcknRateLimiter rateLimiter,
            PlatformTransactionManager transactionManager) {

        this.repository = repository;
        this.crypto = crypto;
        this.rateLimiter = rateLimiter;

        this.registrationTransaction =
                new TransactionTemplate(transactionManager);

        this.registrationTransaction.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Returns only registration status, never the stored TCKN.
     */
    boolean isRegistered(long accountId) {
        if (accountId <= 0) {
            throw new AuthException(AuthError.UNAUTHENTICATED);
        }

        return repository.isRegistered(accountId);
    }

    /**
     * Counts attempts before validation and commits the rate-limit
     * state independently of the registration transaction.
     */
    void register(long accountId, String tckn) {
        if (accountId <= 0) {
            throw new AuthException(AuthError.UNAUTHENTICATED);
        }

        // Registration owns its transaction boundaries.
        // An outer transaction could already hold conflicting locks.
        if (TransactionSynchronizationManager
                .isActualTransactionActive()) {

            throw new IllegalStateException(
                    "TCKN registration requires no outer transaction");
        }

        rateLimiter.acquire(accountId);

        if (!TcknValidator.isValid(tckn)) {
            throw new AuthException(
                    AuthError.INVALID_TCKN, "tckn");
        }

        byte[] lookupHash = crypto.lookupHash(tckn);

        try {
            registerWithRetry(accountId, tckn, lookupHash);
        }
        finally {
            Arrays.fill(lookupHash, (byte) 0);
        }
    }

    private void registerWithRetry(
            long accountId,
            String tckn,
            byte[] lookupHash) {

        for (int attempt = 1; ; attempt++) {
            try {
                registrationTransaction.executeWithoutResult(
                        status -> registerAtomically(
                                accountId, tckn, lookupHash));

                return;
            }
            catch (DuplicateKeyException duplicate) {
                // The transaction has already rolled back.
                // Do not expose SQL, lookup hashes or account details.
                throw registrationConflict();
            }
            catch (PessimisticLockingFailureException contention) {
                if (attempt >= LOCK_ATTEMPTS) {
                    throw contention;
                }
            }
        }
    }

    private void registerAtomically(
            long accountId,
            String tckn,
            byte[] lookupHash) {

        if (!repository.lockActivePatient(accountId)) {
            throw new AuthException(AuthError.FORBIDDEN);
        }

        if (repository.isRegistered(accountId)) {
            if (repository.matchesRegisteredIdentifier(
                    accountId, lookupHash)) {

                // Idempotent success: do not overwrite the record,
                // regenerate its nonce or change registered_at.
                return;
            }

            throw registrationConflict();
        }

        TcknCrypto.EncryptedTckn encrypted =
                crypto.encrypt(accountId, tckn);

        // The database unique key is the final authority.
        // A check-then-insert across accounts is not sufficient.
        repository.insert(
                accountId,
                encrypted,
                lookupHash);
    }

    private static AuthException registrationConflict() {
        return new AuthException(
                AuthError.TCKN_REGISTRATION_CONFLICT);
    }
}
