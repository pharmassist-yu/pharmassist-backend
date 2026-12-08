package com.pharmassist.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.LocalDate;
import java.util.UUID;

import com.pharmassist.backend.medication.MedicationTraceabilityService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class MedicationTraceabilityServiceTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MedicationTraceabilityService service;

    @Test
    void retrievesSourcesAndDistinguishesUnprocessedSectionsFromConfirmedAbsence() {
        String label = UUID.randomUUID().toString().substring(0, 20);
        jdbc.update("INSERT INTO dataset_version (version_label) VALUES (?)", label);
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
        Long medicationId = jdbc.queryForObject(
                "SELECT medication_id FROM medication_product WHERE product_name = ?", Long.class, label);
        jdbc.update("""
                INSERT INTO medication_source (medication_id, source_id)
                SELECT medication_id, primary_source_id FROM medication_product WHERE medication_id = ?
                """, medicationId);
        jdbc.update("""
                INSERT INTO medication_section_coverage (medication_id, section, source_id, source_section)
                SELECT medication_id, 'INTERACTIONS', source_id, 'KÜB 4.5'
                FROM medication_source WHERE medication_id = ?
                """, medicationId);
        jdbc.update("""
                INSERT INTO medication_section_coverage
                    (medication_id, section, coverage_status, source_id, source_section)
                SELECT medication_id, 'CONTRAINDICATIONS', 'NONE_DOCUMENTED', source_id, 'KÜB 4.3'
                FROM medication_source WHERE medication_id = ?
                """, medicationId);

        var result = service.findByMedicationId(medicationId).orElseThrow();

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
                .extracting(MedicationTraceabilityService.SectionCoverage::section,
                        MedicationTraceabilityService.SectionCoverage::coverageStatus)
                .containsExactlyInAnyOrder(
                        tuple("INTERACTIONS", "NOT_EXTRACTED"),
                        tuple("CONTRAINDICATIONS", "NONE_DOCUMENTED"));

        jdbc.update("UPDATE medication_product SET name_status = 'VERIFIED' WHERE medication_id = ?",
                medicationId);
        assertThat(service.findByMedicationId(medicationId).orElseThrow().verification().nameStatus())
                .isEqualTo("UNVERIFIED");

        jdbc.update("""
                INSERT INTO validation_record
                    (medication_id, reviewer, review_date, outcome, checked_fields, dataset_version_id)
                SELECT medication_id, 'Synthetic reviewer', '2026-01-03', 'APPROVED',
                       JSON_ARRAY('product_name'), dataset_version_id
                FROM medication_product WHERE medication_id = ?
                """, medicationId);
        var reviewed = service.findByMedicationId(medicationId).orElseThrow();
        assertThat(reviewed.verification().nameStatus()).isEqualTo("VERIFIED");
        assertThat(reviewed.reviews()).singleElement().satisfies(review ->
                assertThat(review.reviewer()).isEqualTo("Synthetic reviewer"));
    }
}