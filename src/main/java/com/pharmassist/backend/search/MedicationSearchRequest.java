package com.pharmassist.backend.search;

import java.util.regex.Pattern;

record MedicationSearchRequest(String query, Filter filter, Sort sortBy) {
    private static final Pattern ALLOWED = Pattern.compile("[a-zA-Z0-9çğıöşüÇĞİÖŞÜ ./+\\-(),%&]+");
    private static final Pattern LETTER = Pattern.compile("[a-zA-ZçğıöşüÇĞİÖŞÜ]");
    private static final Pattern DIGIT = Pattern.compile("[0-9]");

    enum Filter {
        NAME("name"), ACTIVE_INGREDIENT("activeIngredient");

        final String wire;

        Filter(String wire) {
            this.wire = wire;
        }
    }

    enum Sort {
        RELEVANCE("relevance"), NAME_ASC("nameAsc"), NAME_DESC("nameDesc");

        final String wire;

        Sort(String wire) {
            this.wire = wire;
        }
    }

    static MedicationSearchRequest parse(String rawQuery, String rawFilter, String rawSort) {
        String query = MedicationSearchText.normalizeInput(rawQuery);
        if (query.isEmpty()) throw invalidQuery("empty", "Arama metni boş olamaz.");
        if (!ALLOWED.matcher(query).matches())
            throw invalidQuery("invalid-chars", "Arama metninde desteklenmeyen karakter var.");
        if (query.length() > 100) throw invalidQuery("too-long", "Arama metni 100 karakteri aşamaz.");
        long letters = LETTER.matcher(query).results().count();
        if (letters == 0 && DIGIT.matcher(query).find())
            throw invalidQuery("digits-only", "Arama metni yalnızca rakamlardan oluşamaz.");
        if (letters < 2) throw invalidQuery("too-short", "Arama metni en az iki harf içermelidir.");
        Filter filter = switch (rawFilter == null ? "name" : rawFilter) {
            case "name" -> Filter.NAME;
            case "activeIngredient" -> Filter.ACTIVE_INGREDIENT;
            default -> throw new InvalidInput("INVALID_FILTER", "filter", "unsupported", "Desteklenmeyen arama filtresi.");
        };
        Sort sort = switch (rawSort == null ? "relevance" : rawSort) {
            case "relevance" -> Sort.RELEVANCE;
            case "nameAsc" -> Sort.NAME_ASC;
            case "nameDesc" -> Sort.NAME_DESC;
            default -> throw new InvalidInput("INVALID_SORT_BY", "sortBy", "unsupported", "Desteklenmeyen sıralama.");
        };
        return new MedicationSearchRequest(query, filter, sort);
    }

    private static InvalidInput invalidQuery(String reason, String message) {
        return new InvalidInput("INVALID_QUERY", "query", reason, message);
    }

    static final class InvalidInput extends RuntimeException {
        final String code;
        final String parameter;
        final String reason;

        InvalidInput(String code, String parameter, String reason, String message) {
            super(message);
            this.code = code;
            this.parameter = parameter;
            this.reason = reason;
        }
    }
}
