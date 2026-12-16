package com.pharmassist.backend.auth;

/**
 * Mathematical validation of Turkish national identification numbers.
 * This does not establish identity, ownership or government registration.
 */
public final class TcknValidator {

    private TcknValidator() {
    }

    public static boolean isValid(String value) {
        if (value == null || value.length() != 11) {
            return false;
        }

        if (value.charAt(0) == '0') {
            return false;
        }

        int oddSum = 0;
        int evenSum = 0;
        int firstTenSum = 0;

        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);

            if (character < '0' || character > '9') {
                return false;
            }

            int digit = character - '0';

            if (i < 9) {
                if (i % 2 == 0) {
                    oddSum += digit;
                } else {
                    evenSum += digit;
                }
            }

            if (i < 10) {
                firstTenSum += digit;
            }
        }

        int expectedTenth = Math.floorMod(oddSum * 7 - evenSum, 10);
        int expectedEleventh = firstTenSum % 10;

        return value.charAt(9) - '0' == expectedTenth
                && value.charAt(10) - '0' == expectedEleventh;
    }
}
