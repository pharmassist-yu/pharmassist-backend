package com.pharmassist.backend.auth;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.Test;

import com.pharmassist.backend.auth.TcknRateLimitRepository.State;

import static org.junit.jupiter.api.Assertions.*;

class TcknRateLimiterTest {

    private static final Instant START =
            Instant.parse("2026-01-01T12:00:00Z");

    @Test
    void acceptsFirstAttempt() {
        var step = TcknRateLimiter.admit(
                new State(START, 0, null), START);

        assertTrue(step.admitted());
        assertTrue(step.changed());
        assertEquals(1, step.state().attempts());
        assertEquals(START, step.state().windowStartedAt());
        assertNull(step.state().blockedUntil());
    }

    @Test
    void acceptsFirstFourAttemptsWithoutBlocking() {
        State state = new State(START, 0, null);

        for (int attempt = 1; attempt <= 4; attempt++) {
            var step = TcknRateLimiter.admit(
                    state, START.plusSeconds(attempt));

            assertTrue(step.admitted());
            assertTrue(step.changed());
            assertEquals(attempt, step.state().attempts());
            assertNull(step.state().blockedUntil());

            state = step.state();
        }
    }

    @Test
    void fifthAttemptStartsFifteenMinuteBlock() {
        Instant now = START.plusSeconds(30);

        var step = TcknRateLimiter.admit(
                new State(START, 4, null), now);

        assertTrue(step.admitted());
        assertTrue(step.changed());
        assertEquals(5, step.state().attempts());
        assertEquals(now.plusSeconds(900),
                step.state().blockedUntil());
    }

    @Test
    void sixthAttemptIsRejected() {
        var fifth = TcknRateLimiter.admit(
                new State(START, 4, null), START);

        var sixth = TcknRateLimiter.admit(
                fifth.state(), START.plusSeconds(1));

        assertFalse(sixth.admitted());
        assertFalse(sixth.changed());
        assertEquals(5, sixth.state().attempts());
        assertEquals(fifth.state(), sixth.state());
    }

    @Test
    void repeatedBlockedAttemptsDoNotExtendBlock() {
        Instant blockedUntil = START.plusSeconds(900);

        State blocked = new State(
                START, 5, blockedUntil);

        for (int second = 1; second < 900; second += 30) {
            var step = TcknRateLimiter.admit(
                    blocked, START.plusSeconds(second));

            assertFalse(step.admitted());
            assertFalse(step.changed());
            assertEquals(blocked, step.state());
        }
    }

    @Test
    void rejectsAttemptImmediatelyBeforeBlockExpires() {
        Instant blockedUntil = START.plusSeconds(900);

        State blocked = new State(
                START, 5, blockedUntil);

        var step = TcknRateLimiter.admit(
                blocked,
                blockedUntil.minus(1, ChronoUnit.MICROS));

        assertFalse(step.admitted());
        assertFalse(step.changed());
        assertEquals(blocked, step.state());
    }

    @Test
    void acceptsAttemptExactlyWhenBlockExpires() {
        Instant blockedUntil = START.plusSeconds(900);

        var step = TcknRateLimiter.admit(
                new State(START, 5, blockedUntil),
                blockedUntil);

        assertTrue(step.admitted());
        assertTrue(step.changed());
        assertEquals(1, step.state().attempts());
        assertEquals(blockedUntil,
                step.state().windowStartedAt());
        assertNull(step.state().blockedUntil());
    }

    @Test
    void retainsWindowImmediatelyBeforeExpiration() {
        Instant now = START.plusSeconds(900)
                .minus(1, ChronoUnit.MICROS);

        var step = TcknRateLimiter.admit(
                new State(START, 2, null), now);

        assertTrue(step.admitted());
        assertEquals(3, step.state().attempts());
        assertEquals(START, step.state().windowStartedAt());
    }

    @Test
    void resetsExpiredUnblockedWindow() {
        Instant now = START.plusSeconds(900);

        var step = TcknRateLimiter.admit(
                new State(START, 3, null), now);

        assertTrue(step.admitted());
        assertTrue(step.changed());
        assertEquals(1, step.state().attempts());
        assertEquals(now, step.state().windowStartedAt());
        assertNull(step.state().blockedUntil());
    }

    @Test
    void activeBlockTakesPrecedenceOverExpiredWindow() {
        Instant now = START.plusSeconds(1000);

        State blocked = new State(
                START, 5, START.plusSeconds(1200));

        var step = TcknRateLimiter.admit(blocked, now);

        assertFalse(step.admitted());
        assertFalse(step.changed());
        assertEquals(blocked, step.state());
    }

    @Test
    void exhaustedStateWithoutBlockFailsClosed() {
        Instant now = START.plusSeconds(60);

        var step = TcknRateLimiter.admit(
                new State(START, 5, null), now);

        assertFalse(step.admitted());
        assertTrue(step.changed());
        assertEquals(5, step.state().attempts());
        assertEquals(now.plusSeconds(900),
                step.state().blockedUntil());
    }

    @Test
    void independentAccountsHaveIndependentAdmissionStates() {
        State firstAccount = new State(
                START, 5, START.plusSeconds(900));

        State secondAccount = new State(
                START, 0, null);

        var first = TcknRateLimiter.admit(
                firstAccount, START.plusSeconds(1));

        var second = TcknRateLimiter.admit(
                secondAccount, START.plusSeconds(1));

        assertFalse(first.admitted());
        assertTrue(second.admitted());
        assertEquals(1, second.state().attempts());
    }

    @Test
    void retryAfterRoundsFractionalSecondsUp() {
        assertEquals(2,
                AuthRateLimiter.secondsUntil(
                        START, START.plusMillis(1001)));

        assertEquals(2,
                AuthRateLimiter.secondsUntil(
                        START, START.plusSeconds(1)
                                .plus(1, ChronoUnit.MICROS)));

        assertEquals(1,
                AuthRateLimiter.secondsUntil(
                        START, START.plusSeconds(1)));

        assertEquals(900,
                AuthRateLimiter.secondsUntil(
                        START, START.plusSeconds(899)
                                .plus(1, ChronoUnit.MICROS)));

        assertEquals(1,
                AuthRateLimiter.secondsUntil(
                        START, START.plus(1, ChronoUnit.MICROS)));
    }

    @Test
    void retryAfterNeverReturnsZeroOrNegative() {
        assertEquals(1,
                AuthRateLimiter.secondsUntil(
                        START, START.plusMillis(1)));

        assertEquals(1,
                AuthRateLimiter.secondsUntil(START, START));

        assertEquals(1,
                AuthRateLimiter.secondsUntil(
                        START, START.minusSeconds(1)));
    }

    @Test
    void configuredLimitsMatchRegistrationPolicy() {
        assertEquals(5, TcknRateLimiter.MAX_ATTEMPTS);
        assertEquals(900,
                TcknRateLimiter.WINDOW.toSeconds());
        assertEquals(900,
                TcknRateLimiter.BLOCK.toSeconds());
    }
}
