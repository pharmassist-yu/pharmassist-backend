package com.pharmassist.backend.search;

import java.util.List;
import com.pharmassist.backend.medication.MedicationCatalogRules;

/**
 * Team-leader-approved temporary SCRUM-112 visibility exception. Reassess before production.
 * DRAFT requires verified names/forms and every ingredient relation; routes are not search fields.
 * A reviewed VERIFIED product is eligible, but never implies verified component strengths.
 *
 * <p>A stored VERIFIED status counts only under the SCRUM-111 rule that
 * {@code MedicationTraceabilityService} applies: the latest validation record in the product's
 * dataset version that lists the item in {@code checked_fields} must be APPROVED. Without that,
 * a VERIFIED record is treated as IN_REVIEW and a VERIFIED field as UNVERIFIED.
 */
final class MedicationSearchPolicy {
    /** Shared with medication details so both endpoints expose exactly the same records. */
    static final String PRODUCT_PREDICATE = MedicationCatalogRules.VISIBLE_PRODUCT;

    /** Status of {@code medication_active_ingredient i} as SCRUM-111 reports it. */
    static final String INGREDIENT_STATUS = MedicationCatalogRules.INGREDIENT_STATUS;

    private MedicationSearchPolicy() { }

    static boolean mayReturnStrength(List<String> componentStatuses) {
        return MedicationCatalogRules.mayReturnStrength(componentStatuses);
    }
}
