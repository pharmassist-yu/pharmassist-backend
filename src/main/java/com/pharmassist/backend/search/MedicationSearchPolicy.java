package com.pharmassist.backend.search;

import java.util.List;
import com.pharmassist.backend.medication.MedicationCatalogRules;

/**
 * Team-leader-approved temporary SCRUM-112 visibility exception. Reassess before production.
 * DRAFT requires verified names/forms and every ingredient relation; routes are not search fields.
 * A reviewed VERIFIED product is eligible, but never implies verified component strengths.
 */
final class MedicationSearchPolicy {
    /** Shared with medication details so both endpoints expose exactly the same records. */
    static final String PRODUCT_PREDICATE = MedicationCatalogRules.VISIBLE_PRODUCT;

    private MedicationSearchPolicy() { }

    static boolean mayReturnStrength(List<String> componentStatuses) {
        return !componentStatuses.isEmpty() && componentStatuses.stream().allMatch("VERIFIED"::equals);
    }
}
