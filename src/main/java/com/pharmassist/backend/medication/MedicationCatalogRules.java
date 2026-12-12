package com.pharmassist.backend.medication;

import java.math.BigDecimal;
import java.util.List;

/**
 * Rules shared by every endpoint that reads the medication catalogue (search and details).
 *
 * <p>The visibility predicate is the team-leader-approved temporary SCRUM-112 exception:
 * reviewed VERIFIED products, plus DRAFT products whose name, form and every ingredient relation
 * are verified under the SCRUM-111 review rules. IN_REVIEW, REJECTED and WITHDRAWN products are
 * never visible. Stored statuses are never changed. Reassess before production.
 *
 * <p>A stored VERIFIED status counts only when the latest validation record in the product's
 * dataset version that lists the item in {@code checked_fields} is APPROVED. These SQL expressions
 * use the same effective-status rules as {@code MedicationTraceabilityService}.
 */
public final class MedicationCatalogRules {
    /** SQL predicate over {@code medication_product p}; contains no request input. */
    public static final String VISIBLE_PRODUCT = """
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

    /** Effective record status over {@code medication_product p}. */
    public static final String VALIDATION_STATUS = """
        CASE WHEN p.validation_status = 'VERIFIED' AND NOT %s THEN 'IN_REVIEW'
             ELSE p.validation_status END""".formatted(approved("record"));

    /** Effective field statuses over {@code medication_product p}. */
    public static final String NAME_STATUS = verifiedField("p.name_status", "product_name");
    public static final String FORM_STATUS = verifiedField("p.form_status", "pharmaceutical_form");
    public static final String ROUTE_STATUS = verifiedField("p.route_status", "routes");

    /** Effective ingredient status over {@code medication_active_ingredient i} and product {@code p}. */
    public static final String INGREDIENT_STATUS = verifiedField("i.verification_status", "active_ingredients");

    private MedicationCatalogRules() { }

    private static String verifiedField(String column, String field) {
        return """
            CASE WHEN %s = 'VERIFIED' AND NOT %s THEN 'UNVERIFIED'
                 ELSE %s END""".formatted(column, approved(field), column);
    }

    /**
     * The latest review for this field wins, including a rejection or correction after approval.
     * The field and column arguments above are constants, never request input.
     */
    private static String approved(String field) {
        return """
            COALESCE((SELECT r.outcome = 'APPROVED' FROM validation_record r
                      WHERE r.medication_id = p.medication_id AND r.dataset_version_id = p.dataset_version_id
                        AND JSON_CONTAINS(r.checked_fields, JSON_QUOTE('%s'))
                      ORDER BY r.review_date DESC, r.validation_id DESC LIMIT 1), FALSE)""".formatted(field);
    }

    /** Search returns a combined strength only when every component has an effective VERIFIED status. */
    public static boolean mayReturnStrength(List<String> componentStatuses) {
        return !componentStatuses.isEmpty() && componentStatuses.stream().allMatch("VERIFIED"::equals);
    }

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
