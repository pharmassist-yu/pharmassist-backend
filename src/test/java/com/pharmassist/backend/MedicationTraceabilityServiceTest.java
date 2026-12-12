package com.pharmassist.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.time.LocalDate;
import java.util.Collections;
import java.util.UUID;

import com.pharmassist.backend.medication.MedicationTraceabilityService;
import com.pharmassist.backend.medication.MedicationTraceabilityService.SectionCoverage;
import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@IsolatedDatabaseTest
@Transactional
class MedicationTraceabilityServiceTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MedicationTraceabilityService service;

    private long medicationId;

    @BeforeEach
    void createDraftProductWithKubSource() {
        String label = newDatasetVersion();
        jdbc.update("INSERT INTO pharmaceutical_form (code, name_tr) VALUES (?, 'Test form')", label);
        jdbc.update("""
                INSERT INTO source_document
                    (document_type, title, url, document_version_date, access_date, last_review_date, file_sha256)
                VALUES ('SMPC_KUB', ?, 'https://example.test/kub.pdf',
                        '2026-01-01', '2026-01-02', '2026-01-03', ?)
                """, label, "0".repeat(64));
        jdbc.update("""
                INSERT INTO medication_product
                    (product_name, form_id, is_combination, primary_source_id, dataset_version_id)
                SELECT ?, f.form_id, FALSE, d.source_id, v.dataset_version_id
                FROM pharmaceutical_form f
                JOIN source_document d ON d.title = f.code
                JOIN dataset_version v ON v.version_label = f.code
                WHERE f.code = ?
                """, label, label);
        medicationId = jdbc.queryForObject(
                "SELECT medication_id FROM medication_product WHERE product_name = ?", Long.class, label);
        jdbc.update("""
                INSERT INTO medication_source (medication_id, source_id)
                SELECT medication_id, primary_source_id FROM medication_product WHERE medication_id = ?
                """, medicationId);
    }

    @Test
    void retrievesSourcesAndDistinguishesUnprocessedSectionsFromConfirmedAbsence() {
        jdbc.update("""
                INSERT INTO medication_section_coverage (medication_id, section, source_id, source_section)
                SELECT medication_id, 'INTERACTIONS', source_id, 'KÜB 4.5'
                FROM medication_source WHERE medication_id = ?
                """, medicationId);
        coverage("CONTRAINDICATIONS", "NONE_DOCUMENTED", "KÜB 4.3");
        review("2026-01-03", "APPROVED", "CONTRAINDICATIONS");

        var result = trace();

        assertThat(result.verification().validationStatus()).isEqualTo("DRAFT");
        assertThat(result.verification().nameStatus()).isEqualTo("UNVERIFIED");
        assertThat(result.verification().formStatus()).isEqualTo("UNVERIFIED");
        assertThat(result.verification().routeStatus()).isEqualTo("UNVERIFIED");
        assertThat(result.sources()).singleElement().satisfies(source -> {
            assertThat(source.documentType()).isEqualTo("SMPC_KUB");
            assertThat(source.url()).isEqualTo("https://example.test/kub.pdf");
            assertThat(source.documentVersionDate()).isEqualTo(LocalDate.of(2026, 1, 1));
            assertThat(source.accessDate()).isEqualTo(LocalDate.of(2026, 1, 2));
        });
        assertThat(result.sections())
                .extracting(SectionCoverage::section, SectionCoverage::coverageStatus)
                .containsExactlyInAnyOrder(
                        tuple("INTERACTIONS", "NOT_EXTRACTED"),
                        tuple("CONTRAINDICATIONS", "NONE_DOCUMENTED"));
    }

    @Test
    void fieldVerificationRequiresDocumentedApproval() {
        jdbc.update("UPDATE medication_product SET name_status = 'VERIFIED' WHERE medication_id = ?",
                medicationId);
        assertThat(trace().verification().nameStatus()).isEqualTo("UNVERIFIED");

        review("2026-01-03", "APPROVED", "product_name");

        var reviewed = trace();
        assertThat(reviewed.verification().nameStatus()).isEqualTo("VERIFIED");
        assertThat(reviewed.reviews()).singleElement().satisfies(review ->
                assertThat(review.reviewer()).isEqualTo("Synthetic reviewer"));
    }

    @Test
    void unreviewedSectionClaimsAreNotReportedAsVerified() {
        coverage("PREGNANCY_LACTATION", "EXTRACTED_VERIFIED", "KÜB 4.6");
        coverage("CONTRAINDICATIONS", "NONE_DOCUMENTED", "KÜB 4.3");
        // An approval of other fields does not cover the sections.
        review("2026-01-03", "APPROVED", "product_name");

        assertThat(trace().sections())
                .extracting(SectionCoverage::section, SectionCoverage::coverageStatus)
                .containsExactlyInAnyOrder(
                        tuple("PREGNANCY_LACTATION", "EXTRACTED_UNVERIFIED"),
                        tuple("CONTRAINDICATIONS", "NOT_EXTRACTED"));

        review("2026-01-04", "APPROVED", "PREGNANCY_LACTATION", "CONTRAINDICATIONS");

        assertThat(trace().sections())
                .extracting(SectionCoverage::section, SectionCoverage::coverageStatus)
                .containsExactlyInAnyOrder(
                        tuple("PREGNANCY_LACTATION", "EXTRACTED_VERIFIED"),
                        tuple("CONTRAINDICATIONS", "NONE_DOCUMENTED"));
    }

    @Test
    void rejectedSectionReviewDoesNotSupportVerifiedCoverage() {
        coverage("INTERACTIONS", "EXTRACTED_VERIFIED", "KÜB 4.5");
        coverage("CONTRAINDICATIONS", "NONE_DOCUMENTED", "KÜB 4.3");
        review("2026-01-03", "REJECTED", "INTERACTIONS", "CONTRAINDICATIONS");

        assertThat(trace().sections())
                .extracting(SectionCoverage::section, SectionCoverage::coverageStatus)
                .containsExactlyInAnyOrder(
                        tuple("INTERACTIONS", "EXTRACTED_UNVERIFIED"),
                        tuple("CONTRAINDICATIONS", "NOT_EXTRACTED"));
    }

    @Test
    void rejectedFieldReviewDoesNotSupportVerifiedStatus() {
        jdbc.update("UPDATE medication_product SET form_status = 'VERIFIED' WHERE medication_id = ?",
                medicationId);
        review("2026-01-03", "REJECTED", "pharmaceutical_form");

        assertThat(trace().verification().formStatus()).isEqualTo("UNVERIFIED");
    }

    @Test
    void laterReviewSupersedesEarlierApproval() {
        jdbc.update("UPDATE medication_product SET route_status = 'VERIFIED' WHERE medication_id = ?",
                medicationId);
        coverage("INTERACTIONS", "EXTRACTED_VERIFIED", "KÜB 4.5");
        review("2026-01-03", "APPROVED", "routes", "INTERACTIONS");
        assertThat(trace().verification().routeStatus()).isEqualTo("VERIFIED");

        review("2026-01-05", "NEEDS_CORRECTION", "routes", "INTERACTIONS");

        var superseded = trace();
        assertThat(superseded.verification().routeStatus()).isEqualTo("UNVERIFIED");
        assertThat(superseded.sections()).singleElement()
                .extracting(SectionCoverage::coverageStatus).isEqualTo("EXTRACTED_UNVERIFIED");
        assertThat(superseded.reviews()).extracting(MedicationTraceabilityService.Review::outcome)
                .containsExactly("NEEDS_CORRECTION", "APPROVED");
    }

    @Test
    void recordLevelVerificationRequiresDocumentedApproval() {
        jdbc.update("""
                UPDATE medication_product SET validation_status = 'VERIFIED', last_review_date = '2026-01-03'
                WHERE medication_id = ?
                """, medicationId);
        assertThat(trace().verification().validationStatus()).isEqualTo("IN_REVIEW");

        // Approving individual fields is not a record-level approval.
        review("2026-01-03", "APPROVED", "product_name", "pharmaceutical_form", "routes");
        assertThat(trace().verification().validationStatus()).isEqualTo("IN_REVIEW");

        review("2026-01-04", "REJECTED", "record");
        assertThat(trace().verification().validationStatus()).isEqualTo("IN_REVIEW");

        review("2026-01-05", "APPROVED", "record");
        var approved = trace().verification();
        assertThat(approved.validationStatus()).isEqualTo("VERIFIED");
        assertThat(approved.lastReviewDate()).isEqualTo(LocalDate.of(2026, 1, 5));
    }

    @Test
    void validationRecordMustUseTheProductDatasetVersion() {
        String otherVersion = newDatasetVersion();

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO validation_record
                    (medication_id, reviewer, review_date, outcome, checked_fields, dataset_version_id)
                SELECT ?, 'Synthetic reviewer', '2026-01-03', 'APPROVED', JSON_ARRAY('product_name'),
                       dataset_version_id
                FROM dataset_version WHERE version_label = ?
                """, medicationId, otherVersion))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(trace().reviews()).isEmpty();
    }

    private MedicationTraceabilityService.Traceability trace() {
        return service.findByMedicationId(medicationId).orElseThrow();
    }

    private String newDatasetVersion() {
        String label = UUID.randomUUID().toString().substring(0, 20);
        jdbc.update("INSERT INTO dataset_version (version_label) VALUES (?)", label);
        return label;
    }

    private void coverage(String section, String status, String sourceSection) {
        jdbc.update("""
                INSERT INTO medication_section_coverage
                    (medication_id, section, coverage_status, source_id, source_section)
                SELECT medication_id, ?, ?, source_id, ?
                FROM medication_source WHERE medication_id = ?
                """, section, status, sourceSection, medicationId);
    }

    private void review(String date, String outcome, String... checkedFields) {
        String placeholders = String.join(", ", Collections.nCopies(checkedFields.length, "?"));
        Object[] arguments = new Object[checkedFields.length + 3];
        arguments[0] = date;
        arguments[1] = outcome;
        System.arraycopy(checkedFields, 0, arguments, 2, checkedFields.length);
        arguments[arguments.length - 1] = medicationId;
        jdbc.update("""
                INSERT INTO validation_record
                    (medication_id, reviewer, review_date, outcome, checked_fields, dataset_version_id)
                SELECT medication_id, 'Synthetic reviewer', ?, ?, JSON_ARRAY(%s), dataset_version_id
                FROM medication_product WHERE medication_id = ?
                """.formatted(placeholders), arguments);
    }
}
