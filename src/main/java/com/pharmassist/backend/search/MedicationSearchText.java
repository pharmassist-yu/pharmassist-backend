package com.pharmassist.backend.search;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Mirrors the client mock's Turkish and accent folding without changing displayed data. */
final class MedicationSearchText {
    private static final Locale TURKISH = Locale.forLanguageTag("tr-TR");
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}\\uFEFF]+");
    private static final Pattern MARKS = Pattern.compile("[\\u0300-\\u036f]");

    private MedicationSearchText() { }

    static String normalizeInput(String text) {
        String value = WHITESPACE.matcher(text == null ? "" : text).replaceAll(" ");
        int start = value.startsWith(" ") ? 1 : 0;
        int end = value.endsWith(" ") ? value.length() - 1 : value.length();
        return start >= end ? "" : value.substring(start, end);
    }

    static String fold(String text) {
        String lower = normalizeInput(text).toLowerCase(TURKISH).replace('ı', 'i');
        return MARKS.matcher(Normalizer.normalize(lower, Normalizer.Form.NFD)).replaceAll("");
    }

    static String likePattern(String foldedQuery) {
        return "%" + foldedQuery.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }
}
