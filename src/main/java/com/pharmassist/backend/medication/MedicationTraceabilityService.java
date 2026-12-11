package com.pharmassist.backend.medication;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MedicationTraceabilityService {

    private final JdbcTemplate jdbc;

    public MedicationTraceabilityService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Optional<Traceability> findByMedicationId(long medicationId) {
        return jdbc.query("""
                SELECT dataset_version_id, validation_status, name_status, form_status,
                       route_status, last_review_date
                FROM medication_product WHERE medication_id = ?
                """, (row, index) -> new ProductVerification(
                row.getLong("dataset_version_id"), new Verification(
                        row.getString("validation_status"), row.getString("name_status"),
                        row.getString("form_status"), row.getString("route_status"),
                        row.getObject("last_review_date", LocalDate.class))), medicationId)
                .stream().findFirst().map(product -> {
                    List<Review> history = reviews(medicationId, product.datasetVersionId());
                    Verification stored = product.verification();
                    LocalDate approvedDate = approvedDate(medicationId, product.datasetVersionId(), "record");
                    Verification effective = new Verification(
                            "VERIFIED".equals(stored.validationStatus()) && approvedDate == null
                                    ? "IN_REVIEW" : stored.validationStatus(),
                            verifiedField(stored.nameStatus(), medicationId, product.datasetVersionId(), "product_name"),
                            verifiedField(stored.formStatus(), medicationId, product.datasetVersionId(), "pharmaceutical_form"),
                            verifiedField(stored.routeStatus(), medicationId, product.datasetVersionId(), "routes"),
                            "VERIFIED".equals(stored.validationStatus()) ? approvedDate : stored.lastReviewDate());
                    return new Traceability(effective, sources(medicationId),
                            ingredients(medicationId, product.datasetVersionId()), routes(medicationId),
                            sections(medicationId, product.datasetVersionId()), history);
                });
    }

    private LocalDate approvedDate(long medicationId, long datasetVersionId, String field) {
        return jdbc.query("""
                SELECT outcome, review_date FROM validation_record
                WHERE medication_id = ? AND dataset_version_id = ?
                  AND JSON_CONTAINS(checked_fields, JSON_QUOTE(?))
                ORDER BY review_date DESC, validation_id DESC LIMIT 1
                """, (row, index) -> "APPROVED".equals(row.getString("outcome"))
                        ? Optional.of(row.getObject("review_date", LocalDate.class))
                        : Optional.<LocalDate>empty(), medicationId, datasetVersionId, field)
                .stream().findFirst().flatMap(date -> date).orElse(null);
    }

    private String verifiedField(String status, long medicationId, long datasetVersionId, String field) {
        if ("VERIFIED".equals(status) && approvedDate(medicationId, datasetVersionId, field) == null) {
            return "UNVERIFIED";
        }
        return status;
    }

    private List<Review> reviews(long medicationId, long datasetVersionId) {
        return jdbc.query("""
                SELECT reviewer, review_date, outcome, checked_fields, issues
                FROM validation_record WHERE medication_id = ? AND dataset_version_id = ?
                ORDER BY review_date DESC, validation_id DESC
                """, (row, index) -> new Review(row.getString("reviewer"),
                row.getObject("review_date", LocalDate.class), row.getString("outcome"),
                row.getString("checked_fields"), row.getString("issues")), medicationId, datasetVersionId);
    }

    private List<Source> sources(long medicationId) {
        return jdbc.query("""
                SELECT d.source_id, d.document_type, d.title, d.url,
                       d.document_version_date, d.access_date, d.last_review_date
                FROM medication_source ms
                JOIN source_document d ON d.source_id = ms.source_id
                WHERE ms.medication_id = ? ORDER BY d.source_id
                """, (row, index) -> new Source(
                row.getLong("source_id"), row.getString("document_type"),
                row.getString("title"), row.getString("url"),
                row.getObject("document_version_date", LocalDate.class),
                row.getObject("access_date", LocalDate.class),
                row.getObject("last_review_date", LocalDate.class)), medicationId);
    }

    // Reviews are looked up in the product's dataset version, the version V5 ties them to.
    private List<IngredientVerification> ingredients(long medicationId, long datasetVersionId) {
        return jdbc.query("""
                SELECT ingredient_id, verification_status, source_id, source_section
                FROM medication_active_ingredient WHERE medication_id = ? ORDER BY ingredient_id
                """, (row, index) -> new IngredientVerification(
                row.getLong("ingredient_id"), row.getString("verification_status"),
                row.getLong("source_id"), row.getString("source_section")), medicationId)
                .stream().map(ingredient -> new IngredientVerification(ingredient.ingredientId(),
                        verifiedField(ingredient.verificationStatus(), medicationId, datasetVersionId,
                                "active_ingredients"),
                        ingredient.sourceId(), ingredient.sourceSection()))
                .toList();
    }

    private List<RouteSource> routes(long medicationId) {
        return jdbc.query("""
                SELECT route_id, source_id, source_section
                FROM medication_route WHERE medication_id = ? ORDER BY route_id
                """, (row, index) -> new RouteSource(
                row.getLong("route_id"), row.getLong("source_id"),
                row.getString("source_section")), medicationId);
    }

    private List<SectionCoverage> sections(long medicationId, long datasetVersionId) {
        return jdbc.query("""
                SELECT section, coverage_status, source_id, source_section
                FROM medication_section_coverage WHERE medication_id = ? ORDER BY section
                """, (row, index) -> new SectionCoverage(
                row.getString("section"), row.getString("coverage_status"),
                row.getLong("source_id"), row.getString("source_section")), medicationId)
                .stream().map(section -> new SectionCoverage(section.section(),
                        documentedCoverage(section, medicationId, datasetVersionId),
                        section.sourceId(), section.sourceSection()))
                .toList();
    }

    /*
     * EXTRACTED_VERIFIED and NONE_DOCUMENTED are claims about a reviewed source section.
     * They stand only when the latest validation record that lists the section name in
     * checked_fields (for example "INTERACTIONS") is APPROVED. Otherwise the extracted
     * text is reported as unverified, and an unconfirmed absence as not extracted.
     */
    private String documentedCoverage(SectionCoverage section, long medicationId, long datasetVersionId) {
        String status = section.coverageStatus();
        boolean needsReview = "EXTRACTED_VERIFIED".equals(status) || "NONE_DOCUMENTED".equals(status);
        if (!needsReview || approvedDate(medicationId, datasetVersionId, section.section()) != null) {
            return status;
        }
        return "EXTRACTED_VERIFIED".equals(status) ? "EXTRACTED_UNVERIFIED" : "NOT_EXTRACTED";
    }

    public record Traceability(Verification verification, List<Source> sources,
            List<IngredientVerification> ingredients, List<RouteSource> routes, List<SectionCoverage> sections,
            List<Review> reviews) {}

    private record ProductVerification(long datasetVersionId, Verification verification) {}

    public record Review(String reviewer, LocalDate reviewDate, String outcome, String checkedFieldsJson,
            String issues) {}

    public record Verification(String validationStatus, String nameStatus, String formStatus,
            String routeStatus, LocalDate lastReviewDate) {}

    public record Source(long sourceId, String documentType, String title, String url,
            LocalDate documentVersionDate, LocalDate accessDate, LocalDate lastReviewDate) {}

    public record IngredientVerification(long ingredientId, String verificationStatus,
            long sourceId, String sourceSection) {}

    public record RouteSource(long routeId, long sourceId, String sourceSection) {}

    // A missing section row carries no confirmed-absence claim.
    public record SectionCoverage(String section, String coverageStatus, long sourceId, String sourceSection) {}
}
