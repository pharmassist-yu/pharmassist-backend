package com.pharmassist.backend.medication;

import java.math.BigDecimal;

/**
 * Rules shared by every endpoint that reads the medication catalogue (search and details).
 *
 * <p>The visibility predicate is the team-leader-approved temporary SCRUM-112 exception:
 * VERIFIED products, plus DRAFT products whose name, form and every ingredient relation are
 * VERIFIED. IN_REVIEW, REJECTED and WITHDRAWN products are never visible. Statuses are never
 * changed. Reassess before production.
 */
public final class MedicationCatalogRules {
    /** SQL predicate over {@code medication_product p}; contains no request input. */
    public static final String VISIBLE_PRODUCT = """
        (p.validation_status = 'VERIFIED'
         OR (p.validation_status = 'DRAFT'
             AND p.name_status = 'VERIFIED' AND p.form_status = 'VERIFIED'
             AND EXISTS (SELECT 1 FROM medication_active_ingredient vi WHERE vi.medication_id = p.medication_id)
             AND NOT EXISTS (SELECT 1 FROM medication_active_ingredient vi
                             WHERE vi.medication_id = p.medication_id AND vi.verification_status <> 'VERIFIED')))
        """;

    private MedicationCatalogRules() { }

    /**
     * Formats one ingredient strength from importer-canonical values, for example {@code 500 mg}
     * or {@code 120 mg / 5 mL}. Nothing is inferred or converted. Single unit doses omit the
     * denominator; other denominators stay explicit.
     */
    public static String strength(BigDecimal value, String unit, BigDecimal perValue, String perUnit,
            String concentrationBasis) {
        String strength = decimal(value) + " " + unit;
        boolean singleDose = "PER_UNIT_DOSE".equals(concentrationBasis)
                && perValue != null && perValue.compareTo(BigDecimal.ONE) == 0;
        if (perValue != null && !singleDose) {
            strength += " / " + decimal(perValue) + " " + perUnit;
        }
        return strength;
    }

    private static String decimal(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
