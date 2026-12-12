package com.pharmassist.backend.search;

import java.util.List;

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
    static final String PRODUCT_PREDICATE = """
        ((p.validation_status = 'VERIFIED' AND %s)
         OR (p.validation_status = 'DRAFT'
             AND p.name_status = 'VERIFIED' AND %s
             AND p.form_status = 'VERIFIED' AND %s
             AND EXISTS (SELECT 1 FROM medication_active_ingredient vi WHERE vi.medication_id = p.medication_id)
             AND NOT EXISTS (SELECT 1 FROM medication_active_ingredient vi
                             WHERE vi.medication_id = p.medication_id AND vi.verification_status <> 'VERIFIED')
             AND %s))
        """.formatted(approved("record"), approved("product_name"), approved("pharmaceutical_form"),
            approved("active_ingredients"));

    /** Status of {@code medication_active_ingredient i} as SCRUM-111 reports it. */
    static final String INGREDIENT_STATUS = """
        CASE WHEN i.verification_status = 'VERIFIED' AND NOT %s THEN 'UNVERIFIED'
             ELSE i.verification_status END""".formatted(approved("active_ingredients"));

    private MedicationSearchPolicy() { }

    /**
     * True when the latest review of {@code field} for product {@code p} in its dataset version is
     * APPROVED; a later REJECTED or NEEDS_CORRECTION record supersedes an earlier approval.
     * {@code field} is always one of the constants above, never request input.
     */
    private static String approved(String field) {
        return """
            COALESCE((SELECT r.outcome = 'APPROVED' FROM validation_record r
                      WHERE r.medication_id = p.medication_id AND r.dataset_version_id = p.dataset_version_id
                        AND JSON_CONTAINS(r.checked_fields, JSON_QUOTE('%s'))
                      ORDER BY r.review_date DESC, r.validation_id DESC LIMIT 1), FALSE)""".formatted(field);
    }

    static boolean mayReturnStrength(List<String> componentStatuses) {
        return !componentStatuses.isEmpty() && componentStatuses.stream().allMatch("VERIFIED"::equals);
    }
}
