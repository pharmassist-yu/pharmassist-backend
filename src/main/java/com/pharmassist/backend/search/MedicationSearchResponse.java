package com.pharmassist.backend.search;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonInclude;

/** Mirrors the client's MedicationSearchResult: items, totalCount and the applied query, filter and sort. */
public record MedicationSearchResponse(List<Item> items, int totalCount, String query, String filter, String sortBy) {
    public record Item(String id, String name, List<String> activeIngredients,
            @JsonInclude(JsonInclude.Include.NON_NULL) String strength, String pharmaceuticalForm) { }
}
