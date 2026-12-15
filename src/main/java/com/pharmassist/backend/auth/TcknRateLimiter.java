package com.pharmassist.backend.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.pharmassist.backend.auth.TcknRateLimitRepository.State;

/**
 * Counts authenticated TCKN registration attempts before validation.
 * Admissions are committed separately from registration transactions.
 */
@Service
class TcknRateLimiter {

    static final int MAX_ATTEMPTS = 5;

    static final Duration WINDOW = Duration.ofMinutes(15);
    static final Duration BLOCK = Duration.ofMinutes(15);

    private static final int LOCK_ATTEMPTS = 3;

    private final TcknRateLimitRepository repository;
    private final Clock clock;
    private final TransactionTemplate transaction;

    TcknRateLimiter(
            TcknRateLimitRepository repository,
            Clock clock,
            PlatformTransactionManager transactionManager) {

        this.repository = repository;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactionManager);

        this.transaction.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    void acquire(long accountId) {
        if (accountId <= 0) {
            throw new IllegalArgumentException("Invalid account");
        }

        for (int attempt = 1; ; attempt++) {
            try {
                Step step = transaction.execute(status -> {
                    State current = repository.lock(
                            accountId,
                            AuthTime.micros(clock.instant()));

                    Instant now = AuthTime.micros(clock.instant());

                    Step result = admit(current, now);

                    if (result.changed()) {
                        repository.save(accountId, result.state());
                    }

                    return result;
                });

                if (!step.admitted()) {
                    throw AuthException.rateLimited(
                            AuthRateLimiter.secondsUntil(
                                    AuthTime.micros(clock.instant()),
                                    step.state().blockedUntil()));
                }

                return;
            }
            catch (PessimisticLockingFailureException contention) {
                if (attempt >= LOCK_ATTEMPTS) {
                    throw contention;
                }
            }
        }
    }

    record Step(
            State state,
            boolean admitted,
            boolean changed) {
    }

    static Step admit(State current, Instant now) {
        if (current.blockedUntil() != null
                && current.blockedUntil().isAfter(now)) {
            return new Step(current, false, false);
        }

        State state = current;

        if (current.blockedUntil() != null
                || !current.windowStartedAt()
                        .isAfter(now.minus(WINDOW))) {

            state = new State(now, 0, null);
        }

        if (state.attempts() >= MAX_ATTEMPTS) {
            return new Step(
                    new State(
                            state.windowStartedAt(),
                            state.attempts(),
                            now.plus(BLOCK)),
                    false,
                    true);
        }

        int nextCount = state.attempts() + 1;

        Instant blockedUntil = nextCount >= MAX_ATTEMPTS
                ? now.plus(BLOCK)
                : null;

        State next = new State(
                state.windowStartedAt(),
                nextCount,
                blockedUntil);

        return new Step(next, true, true);
    }

    @Scheduled(
            initialDelayString = "PT5M",
            fixedDelayString = "PT1H")
    @Transactional
    public void deleteExpiredWindows() {
        Instant now = AuthTime.micros(clock.instant());

        repository.deleteExpired(
                now.minus(WINDOW), now);
    }
}
