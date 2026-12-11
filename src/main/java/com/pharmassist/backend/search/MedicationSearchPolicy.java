package com.pharmassist.backend.search;

import java.util.List;

/**
 * Team-leader-approved temporary SCRUM-112 visibility exception. Reassess before production.
 * DRAFT requires verified names/forms and every ingredient relation; routes are not search fields.
 * A reviewed VERIFIED product is eligible, but never implies verified component strengths.
 */
final class MedicationSearchPolicy {
    static final String PRODUCT_PREDICATE = """
        (p.validation_status = 'VERIFIED'
         OR (p.validation_status = 'DRAFT'
             AND p.name_status = 'VERIFIED' AND p.form_status = 'VERIFIED'
             AND EXISTS (SELECT 1 FROM medication_active_ingredient vi WHERE vi.medication_id = p.medication_id)
             AND NOT EXISTS (SELECT 1 FROM medication_active_ingredient vi
                             WHERE vi.medication_id = p.medication_id AND vi.verification_status <> 'VERIFIED')))
        """;

    private MedicationSearchPolicy() { }

    static boolean mayReturnStrength(List<String> componentStatuses) {
        return !componentStatuses.isEmpty() && componentStatuses.stream().allMatch("VERIFIED"::equals);
    }
}
