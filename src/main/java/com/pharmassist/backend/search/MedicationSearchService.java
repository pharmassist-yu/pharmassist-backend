package com.pharmassist.backend.search;

import java.text.Collator;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;
import com.pharmassist.backend.search.MedicationSearchResponse.Item;

@Service
class MedicationSearchService {
    private final MedicationSearchRepository repository;

    MedicationSearchService(MedicationSearchRepository repository) {
        this.repository = repository;
    }

    MedicationSearchResponse search(MedicationSearchRequest request) {
        List<Item> items = repository.find(request).stream().sorted(comparator(request)).toList();
        return new MedicationSearchResponse(items, items.size(), request.query(),
                request.filter().wire, request.sortBy().wire);
    }

    static Comparator<Item> comparator(MedicationSearchRequest request) {
        // Collator is mutable: each request owns its instance, including concurrent requests.
        Collator turkish = Collator.getInstance(Locale.forLanguageTag("tr-TR"));
        turkish.setDecomposition(Collator.CANONICAL_DECOMPOSITION);
        Comparator<Item> byName = (left, right) -> turkish.compare(left.name(), right.name());
        Comparator<Item> order = switch (request.sortBy()) {
            case NAME_ASC -> byName;
            case NAME_DESC -> byName.reversed();
            case RELEVANCE -> Comparator.<Item>comparingInt(item -> relevance(item, request.query()))
                    .reversed().thenComparing(byName);
        };
        // Stable DB identity preserves separate same-name strengths/forms and deterministic ties.
        return order.thenComparingLong(item -> Long.parseLong(item.id()));
    }

    static int relevance(Item item, String query) {
        String folded = MedicationSearchText.fold(query);
        String name = MedicationSearchText.fold(item.name());
        if (name.startsWith(folded)) return 4;
        if (item.activeIngredients().stream().anyMatch(value -> MedicationSearchText.fold(value).startsWith(folded))) return 3;
        if (name.contains(folded)) return 2;
        if (item.activeIngredients().stream().anyMatch(value -> MedicationSearchText.fold(value).contains(folded))) return 1;
        return 0;
    }
}
