package com.pharmassist.backend.auth;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TcknValidatorTest {

    // Artificial checksum fixtures only. No real identity lookup.
    private static final String SYNTHETIC = "10000000146";

    @Test
    void acceptsValidSyntheticIdentifier() {
        assertTrue(TcknValidator.isValid(SYNTHETIC));
    }

    @Test
    void rejectsNull() {
        assertFalse(TcknValidator.isValid(null));
    }

    @Test
    void rejectsEmptyValue() {
        assertFalse(TcknValidator.isValid(""));
    }

    @Test
    void rejectsShortValue() {
        assertFalse(TcknValidator.isValid("1234567890"));
    }

    @Test
    void rejectsLongValue() {
        assertFalse(TcknValidator.isValid("123456789012"));
    }

    @Test
    void rejectsLeadingZero() {
        assertFalse(TcknValidator.isValid("00000000000"));
    }

    @Test
    void rejectsLetters() {
        assertFalse(TcknValidator.isValid("10000000A46"));
    }

    @Test
    void rejectsWhitespace() {
        assertFalse(TcknValidator.isValid("10000000 46"));
        assertFalse(TcknValidator.isValid(" " + SYNTHETIC));
        assertFalse(TcknValidator.isValid(SYNTHETIC + " "));
    }

    @Test
    void rejectsNonAsciiDigits() {
        assertFalse(TcknValidator.isValid("\u0661" + SYNTHETIC.substring(1)));
    }

    @Test
    void rejectsIncorrectTenthDigitEvenWithCorrectEleventhDigit() {
        assertFalse(TcknValidator.isValid("10000000157"));
    }

    @Test
    void rejectsIncorrectEleventhDigit() {
        assertFalse(TcknValidator.isValid("10000000147"));
    }

    @Test
    void handlesNegativeModuloCorrectly() {
        assertTrue(TcknValidator.isValid("19000000088"));
    }
}
