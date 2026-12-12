package com.pharmassist.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.pharmassist.backend.medication.MedicationTraceabilityService;
import com.pharmassist.backend.medication.MedicationTraceabilityService.SectionCoverage;
import com.pharmassist.backend.medication.MedicationTraceabilityService.Source;
import java.time.LocalDate;
import java.util.List;
import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SCRUM-119 acceptance check. Surefire's default includes do not match this class, so it runs only
 * when named explicitly, after the samples were imported into the isolated test schema. See
 * docs/scrum-111-acceptance.md.
 */
@IsolatedDatabaseTest
class Scrum119TraceabilityAcceptance {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MedicationTraceabilityService service;

    @Test
    void readsTraceabilityForTheImportedScrum119Samples() {
        var samples = jdbc.query("""
                SELECT t.sample_id, t.medication_id
                FROM sample_medication_import t
                JOIN dataset_version v ON v.dataset_version_id = t.dataset_version_id
                WHERE v.version_label = 'scrum-119'
                """, (row, index) -> new Sample(row.getString("sample_id"), row.getLong("medication_id")));

        assertThat(samples).extracting(Sample::id).containsExactlyInAnyOrder(
                "S01", "S02", "S03", "S04", "S05", "S07", "S08", "S09", "S10", "S11",
                "S13", "S14", "S15", "S16", "S17", "S18", "S19", "S20", "S21", "S22");

        for (Sample sample : samples) {
            var trace = service.findByMedicationId(sample.medicationId())
                    .orElseThrow(() -> new AssertionError("Missing medication for " + sample.id()));

            assertThat(trace.sources()).as("%s sources", sample.id()).extracting(Source::documentType)
                    .containsExactlyInAnyOrder("SMPC_KUB", "PIL_KT");
            for (Source source : trace.sources()) {
                assertThat(source.url()).startsWith("https://");
                assertThat(source.documentVersionDate()).isNotNull();
                assertThat(source.accessDate()).isNotNull();
            }

            long primarySource = trace.sources().stream()
                    .filter(source -> "SMPC_KUB".equals(source.documentType()))
                    .findFirst().orElseThrow().sourceId();
            assertThat(trace.ingredients()).as("%s ingredients", sample.id()).isNotEmpty()
                    .allSatisfy(ingredient -> {
                        assertThat(ingredient.sourceId()).isEqualTo(primarySource);
                        assertThat(ingredient.sourceSection()).isNotBlank();
                    });
            assertThat(trace.routes()).as("%s routes", sample.id()).isNotEmpty().allSatisfy(route -> {
                assertThat(route.sourceId()).isEqualTo(primarySource);
                assertThat(route.sourceSection()).isNotBlank();
            });

            String pregnancyCoverage = "S01".equals(sample.id()) ? "EXTRACTED_UNVERIFIED" : "NOT_EXTRACTED";
            assertThat(trace.sections()).as("%s coverage", sample.id())
                    .extracting(SectionCoverage::section, SectionCoverage::coverageStatus)
                    .containsExactlyInAnyOrder(
                            tuple("CONTRAINDICATIONS", "NOT_EXTRACTED"),
                            tuple("INTERACTIONS", "NOT_EXTRACTED"),
                            tuple("PREGNANCY_LACTATION", pregnancyCoverage));
            assertThat(trace.sections()).allSatisfy(section -> {
                assertThat(section.sourceId()).isEqualTo(primarySource);
                assertThat(section.sourceSection()).isNotBlank();
            });

            int reviewDay = switch (sample.id()) {
                case "S01" -> 4;
                case "S02", "S03", "S07", "S08" -> 5;
                default -> 7;
            };
            assertThat(trace.reviews()).as("%s review history", sample.id()).anySatisfy(review -> {
                assertThat(review.reviewer()).isEqualTo("Hatice K\u00fcbra");
                assertThat(review.reviewDate()).isEqualTo(LocalDate.of(2026, 12, reviewDay));
                assertThat(review.outcome()).isEqualTo("APPROVED");
                assertThat(review.checkedFieldsJson()).contains(
                        "product_name", "active_ingredients", "pharmaceutical_form", "routes");
            });
            var verification = trace.verification();
            assertThat(verification.validationStatus()).isEqualTo("DRAFT");
            assertThat(List.of(verification.nameStatus(), verification.formStatus(),
                    verification.routeStatus())).containsOnly("VERIFIED");
            assertThat(trace.ingredients()).allSatisfy(ingredient ->
                    assertThat(ingredient.verificationStatus()).isEqualTo("VERIFIED"));
        }
    }

    private record Sample(String id, long medicationId) {}
}
