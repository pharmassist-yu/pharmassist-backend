package com.pharmassist.backend.informationpresentation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the 20 SCRUM-119 samples after import and the documented SCRUM-111 field reviews.
 * Named explicitly by the isolated fixture runner after MedicationSearchAcceptance; the class
 * does not match Surefire's default includes during the initial clean verify on the empty schema.
 */
@IsolatedDatabaseTest
@AutoConfigureMockMvc
@Transactional
class MedicationDetailsAcceptance {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @Test
    void everyImportedSampleReturnsItsRecordedFieldsSourcesAndStatuses() throws Exception {
        String samples = System.getenv("PHARMASSIST_SCRUM112_SAMPLES");
        assertThat(samples).as("original pinned sample directory from the isolated fixture runner").isNotBlank();
        List<Path> files;
        try (var paths = Files.list(Path.of(samples))) {
            files = paths.filter(path -> path.getFileName().toString().matches("S[0-9]+\\.json")).sorted().toList();
        }
        assertThat(files).hasSize(20);
        String unitCodes = System.getenv("PHARMASSIST_IMPORTER_UNIT_CODES");
        assertThat(unitCodes).as("unit codes exported from the importer by the isolated fixture runner").isNotBlank();
        Map<String, String> units = JsonPath.parse(Files.readString(Path.of(unitCodes))).read("$");
        int combinations = 0;
        for (Path file : files) {
            DocumentContext original = JsonPath.parse(Files.readString(file));
            String sampleId = original.read("$.sample_id");
            long id = jdbc.queryForObject("SELECT medication_id FROM sample_medication_import WHERE sample_id = ?",
                    Long.class, sampleId);
            DocumentContext details = details(id);

            assertThat(details.<String>read("$.id")).isEqualTo(Long.toString(id));
            assertThat(details.<String>read("$.name")).isEqualTo(original.read("$.product_name", String.class));
            assertThat(details.<String>read("$.pharmaceuticalForm").toLowerCase(Locale.ROOT))
                    .isEqualTo(original.read("$.pharmaceutical_form", String.class).toLowerCase(Locale.ROOT));
            assertThat(details.<String>read("$.routeOfAdministration"))
                    .isEqualTo(String.join(", ", original.<List<String>>read("$.routes")));
            // All samples are DRAFT with verified fields: visible, overall unverified, fields verified.
            assertThat(details.<String>read("$.verificationStatus")).isEqualTo("unverified");
            assertThat(details.<Map<String, String>>read("$.fieldVerification")).containsExactlyInAnyOrderEntriesOf(Map.of(
                    "name", "verified", "pharmaceuticalForm", "verified", "routeOfAdministration", "verified"));

            List<Map<String, Object>> expected = original.read("$.active_ingredients");
            List<Map<String, Object>> actual = details.read("$.activeIngredients");
            assertThat(actual).hasSize(expected.size());
            if (expected.size() > 1) combinations++;
            for (Map<String, Object> component : expected) {
                assertThat(actual).as(sampleId + " " + component.get("name")).anySatisfy(item -> {
                    // The importer shares ingredients case-insensitively and keeps the first display label.
                    assertThat(fold(item.get("name").toString())).isEqualTo(fold(component.get("name").toString()));
                    assertThat(item.get("strength")).isEqualTo(expectedStrength(component, units));
                    assertThat(item.get("verificationStatus")).isEqualTo("verified");
                });
            }

            List<Map<String, Object>> sources = details.read("$.sources");
            assertThat(sources).extracting(source -> source.get("documentType")).containsExactly("KÜB", "KT");
            for (Map<String, Object> source : sources) {
                String key = "KÜB".equals(source.get("documentType")) ? "KUB" : "KT";
                assertThat(source.get("url")).isEqualTo(original.read("$.sources." + key + ".url"));
                assertThat(source.get("lastUpdated")).isEqualTo(original.read("$.sources." + key + ".document_date"));
                assertThat(source.get("publisher")).isEqualTo("TİTCK");
                assertThat(source.get("verificationStatus")).isEqualTo("unverified");
                assertThat(source.get("title").toString()).isNotBlank();
            }

            // No clinical content exists in the schema: never invented, always explicitly absent.
            for (String field : List.of("overview", "dosage", "commonSideEffects", "precautions")) {
                assertThat(details.<Object>read("$." + field)).as(sampleId + " " + field).isNull();
            }
            assertThat(details.<List<?>>read("$.tags")).isEmpty();
        }
        assertThat(combinations).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM medication_product WHERE validation_status='DRAFT'", Integer.class))
                .isEqualTo(20);
    }

    @Test
    void searchResultIdsOpenTheMatchingDetails() throws Exception {
        String body = mvc.perform(get("/api/medications/search").param("query", "abilify"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<Map<String, Object>> items = JsonPath.parse(body).read("$.items");
        assertThat(items).hasSize(3);
        for (Map<String, Object> item : items) {
            DocumentContext details = details(Long.parseLong(item.get("id").toString()));
            assertThat(details.<String>read("$.name")).isEqualTo(item.get("name"));
            assertThat(details.<String>read("$.pharmaceuticalForm")).isEqualTo(item.get("pharmaceuticalForm"));
        }
    }

    @Test
    void combinationReturnsEveryIngredientWithItsOwnStrength() throws Exception {
        long id = jdbc.queryForObject("SELECT medication_id FROM sample_medication_import WHERE sample_id='S03'", Long.class);
        List<Map<String, Object>> ingredients = details(id).read("$.activeIngredients");
        assertThat(ingredients).extracting(item -> item.get("strength")).containsExactlyInAnyOrder("250 mg", "150 mg", "50 mg");
    }

    @Test
    void missingAndUnverifiedInformationStayDistinguishable() throws Exception {
        // No route rows are copied: the route is missing, not unverified.
        long id = fixture("Details missing route", "DRAFT", "VERIFIED", "VERIFIED", "VERIFIED");
        DocumentContext details = details(id);
        assertThat(details.<Object>read("$.routeOfAdministration")).isNull();
        assertThat(details.<String>read("$.fieldVerification.routeOfAdministration")).isEqualTo("missing");
        assertThat(details.<String>read("$.fieldVerification.name")).isEqualTo("verified");

        copyRoutes(id);
        jdbc.update("UPDATE medication_product SET route_status='AMBIGUOUS' WHERE medication_id=?", id);
        details = details(id);
        assertThat(details.<String>read("$.routeOfAdministration")).isEqualTo("ORAL");
        assertThat(details.<String>read("$.fieldVerification.routeOfAdministration")).isEqualTo("unverified");
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNVERIFIED", "AMBIGUOUS"})
    void reviewedProductShowsUnverifiedFieldsAndIngredientStrengthsWithTheirStatus(String status) throws Exception {
        long id = fixture("Details reviewed", "VERIFIED", "VERIFIED", status, status);
        DocumentContext details = details(id);
        assertThat(details.<String>read("$.verificationStatus")).isEqualTo("verified");
        assertThat(details.<String>read("$.fieldVerification.pharmaceuticalForm")).isEqualTo("unverified");
        assertThat(details.<List<Map<String, Object>>>read("$.activeIngredients")).singleElement().satisfies(item -> {
            assertThat(item.get("strength")).isEqualTo("500 mg");
            assertThat(item.get("verificationStatus")).isEqualTo("unverified");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"REJECTED", "WITHDRAWN", "IN_REVIEW"})
    void recordsOutsideTheVisibilityPolicyAreNotFound(String status) throws Exception {
        long id = fixture("Details hidden", status, "VERIFIED", "VERIFIED", "VERIFIED");
        notFound(id);
    }

    @Test
    void draftWithAnUnverifiedRequiredFieldIsNotFound() throws Exception {
        notFound(fixture("Details draft name", "DRAFT", "UNVERIFIED", "VERIFIED", "VERIFIED"));
        notFound(fixture("Details draft ingredient", "DRAFT", "VERIFIED", "VERIFIED", "AMBIGUOUS"));
    }

    @Test
    void storedVerifiedRecordNeedsItsOwnApprovedReview() throws Exception {
        long id = unreviewedFixture("Details record approval", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED");
        notFoundInSearchAndDetails(id);
        review(id, "2026-12-11", "APPROVED", "product_name", "pharmaceutical_form", "routes", "active_ingredients");
        notFoundInSearchAndDetails(id);
        review(id, "2026-12-11", "APPROVED", "record");
        assertThat(details(id).<String>read("$.verificationStatus")).isEqualTo("verified");
        assertThat(search("details record approval").<List<String>>read("$.items[*].id")).containsExactly(Long.toString(id));
    }

    @ParameterizedTest
    @ValueSource(strings = {"product_name", "pharmaceutical_form", "active_ingredients"})
    void draftRequiresApprovalOfEveryRequiredFieldAndLaterRejectionHidesIt(String field) throws Exception {
        long id = unreviewedFixture("Details draft review", "DRAFT", "VERIFIED", "VERIFIED", "VERIFIED");
        String[] otherFields = List.of(ALL_REVIEWED_FIELDS).stream().filter(value -> !field.equals(value)).toArray(String[]::new);
        review(id, "2026-12-11", "APPROVED", otherFields);
        notFoundInSearchAndDetails(id);
        review(id, "2026-12-11", "APPROVED", field);
        assertThat(details(id).<String>read("$.verificationStatus")).isEqualTo("unverified");
        review(id, "2026-12-12", "REJECTED", field);
        notFoundInSearchAndDetails(id);
    }

    @Test
    void recordApprovalDoesNotApproveStoredVerifiedFieldsOrIngredientStrengths() throws Exception {
        long id = unreviewedFixture("Details fields without review", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED");
        copyRoutes(id);
        review(id, "2026-12-11", "APPROVED", "record");
        DocumentContext details = details(id);
        assertThat(details.<String>read("$.verificationStatus")).isEqualTo("verified");
        assertUnverifiedFieldsAndIngredient(details);
        assertThat(search("details fields without review").<List<Map<String, Object>>>read("$.items"))
                .singleElement().satisfies(item -> {
                    assertThat(item.get("id")).isEqualTo(Long.toString(id));
                    assertThat(item).doesNotContainKey("strength");
                });
    }

    @Test
    void laterFieldRejectionsDowngradeTheirStatusesWithoutHidingAnApprovedRecord() throws Exception {
        long id = fixture("Details field rejections", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED");
        copyRoutes(id);
        review(id, "2026-12-12", "REJECTED", "product_name", "pharmaceutical_form", "routes", "active_ingredients");
        DocumentContext details = details(id);
        assertThat(details.<String>read("$.verificationStatus")).isEqualTo("verified");
        assertUnverifiedFieldsAndIngredient(details);
    }

    @Test
    void sameDayReviewsUseTheLatestIdForEachReviewedField() throws Exception {
        long id = fixture("Details same day reviews", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED");
        review(id, "2026-12-11", "REJECTED", "product_name", "active_ingredients");
        DocumentContext rejected = details(id);
        assertThat(rejected.<String>read("$.fieldVerification.name")).isEqualTo("unverified");
        assertThat(rejected.<List<String>>read("$.activeIngredients[*].verificationStatus")).containsExactly("unverified");

        review(id, "2026-12-11", "APPROVED", "active_ingredients");
        DocumentContext restoredIngredient = details(id);
        assertThat(restoredIngredient.<List<String>>read("$.activeIngredients[*].verificationStatus")).containsExactly("verified");
        assertThat(restoredIngredient.<String>read("$.fieldVerification.name")).isEqualTo("unverified");
        assertThat(restoredIngredient.<String>read("$.fieldVerification.pharmaceuticalForm")).isEqualTo("verified");

        review(id, "2026-12-11", "NEEDS_CORRECTION", "record");
        notFound(id);
        review(id, "2026-12-11", "APPROVED", "record");
        assertThat(details(id).<String>read("$.fieldVerification.name")).isEqualTo("unverified");
    }

    @Test
    void reviewDateTakesPriorityOverInsertionOrder() throws Exception {
        long id = fixture("Details review date", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED");
        review(id, "2026-12-10", "REJECTED", ALL_REVIEWED_FIELDS);
        assertThat(details(id).<String>read("$.fieldVerification.name")).isEqualTo("verified");
        review(id, "2026-12-12", "REJECTED", "record");
        review(id, "2026-12-11", "APPROVED", "record");
        notFound(id);
    }

    @Test
    void recordAndFieldApprovalsDoNotClaimPerDocumentVerification() throws Exception {
        long id = fixture("Details source evidence", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED");
        DocumentContext details = details(id);
        assertThat(details.<String>read("$.verificationStatus")).isEqualTo("verified");
        assertThat(details.<Map<String, String>>read("$.fieldVerification"))
                .containsEntry("name", "verified").containsEntry("pharmaceuticalForm", "verified");
        assertThat(details.<List<Map<String, Object>>>read("$.sources")).hasSize(2).allSatisfy(source -> {
            assertThat(source.get("verificationStatus")).isEqualTo("unverified");
            assertThat(source.get("url").toString()).startsWith("https://");
            assertThat(source.get("lastUpdated")).isNotNull();
        });
    }

    @Test
    void supersededSourcesAreReplacedAndForeignHostsClaimNoPublisher() throws Exception {
        long id = fixture("Details sources", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED");
        long old = jdbc.queryForObject("""
            SELECT s.source_id FROM medication_source ms JOIN source_document s ON s.source_id = ms.source_id
            WHERE ms.medication_id = ? AND s.document_type = 'SMPC_KUB'
            """, Long.class, id);
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                INSERT INTO source_document(document_type, title, url, document_version_date, access_date,
                  last_review_date, file_sha256, language)
                SELECT document_type, 'Yeni KÜB', 'https://example.org/kub.pdf', '2026-12-01', access_date,
                  last_review_date, file_sha256, language FROM source_document WHERE source_id = ?
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, old);
            return statement;
        }, key);
        long replacement = key.getKey().longValue();
        jdbc.update("UPDATE source_document SET superseded_by_source_id=? WHERE source_id=?", replacement, old);
        jdbc.update("INSERT INTO medication_source VALUES (?, ?)", id, replacement);

        List<Map<String, Object>> sources = details(id).read("$.sources");
        assertThat(sources).extracting(source -> source.get("id")).doesNotContain(Long.toString(old))
                .contains(Long.toString(replacement));
        assertThat(sources).filteredOn(source -> Long.toString(replacement).equals(source.get("id"))).singleElement()
                .satisfies(source -> {
                    assertThat(source).doesNotContainKey("publisher");
                    assertThat(source.get("lastUpdated")).isEqualTo("2026-12-01");
                    assertThat(source.get("documentType")).isEqualTo("KÜB");
                });
    }

    @Test
    void absentAndMalformedIdsReturnTheDocumentedErrors() throws Exception {
        long next = jdbc.queryForObject("SELECT COALESCE(MAX(medication_id), 0) + 1000 FROM medication_product", Long.class);
        notFound(next);
        for (String bad : List.of("abc", "0", "-1", "1.5", "01", "1e3", "9".repeat(19), "%20")) {
            mvc.perform(get("/api/medications/{id}", bad))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_MEDICATION_ID"))
                    .andExpect(jsonPath("$.parameter").value("id"));
        }
    }

    @Test
    void searchPathIsNotShadowedByTheDetailsPath() throws Exception {
        mvc.perform(get("/api/medications/search").param("query", "parol"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isArray());
    }

    private void notFound(long id) throws Exception {
        mvc.perform(get("/api/medications/{id}", Long.toString(id)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEDICATION_NOT_FOUND"))
                .andExpect(jsonPath("$.parameter").value("id"));
    }

    private void notFoundInSearchAndDetails(long id) throws Exception {
        notFound(id);
        assertThat(search("details").<List<String>>read("$.items[*].id")).doesNotContain(Long.toString(id));
    }

    private DocumentContext search(String query) throws Exception {
        return JsonPath.parse(mvc.perform(get("/api/medications/search").param("query", query))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private DocumentContext details(long id) throws Exception {
        return JsonPath.parse(mvc.perform(get("/api/medications/{id}", Long.toString(id)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private void assertUnverifiedFieldsAndIngredient(DocumentContext details) {
        assertThat(details.<Map<String, String>>read("$.fieldVerification")).containsExactlyInAnyOrderEntriesOf(Map.of(
                "name", "unverified", "pharmaceuticalForm", "unverified", "routeOfAdministration", "unverified"));
        assertThat(details.<String>read("$.routeOfAdministration")).isEqualTo("ORAL");
        assertThat(details.<List<Map<String, Object>>>read("$.activeIngredients")).singleElement().satisfies(ingredient -> {
            assertThat(ingredient.get("strength")).isEqualTo("500 mg");
            assertThat(ingredient.get("verificationStatus")).isEqualTo("unverified");
        });
    }

    private void copyRoutes(long id) {
        jdbc.update("INSERT INTO medication_route SELECT ?, route_id, source_id, source_section FROM medication_route "
                + "WHERE medication_id=(SELECT medication_id FROM sample_medication_import WHERE sample_id='S01')", id);
    }

    private static String expectedStrength(Map<String, Object> component, Map<String, String> units) {
        String strength = plain(component.get("strength_value")) + " " + unit(component.get("strength_unit"), units);
        Object per = component.get("per_value");
        boolean singleDose = "PER_UNIT_DOSE".equals(component.get("concentration_basis"))
                && per != null && new BigDecimal(per.toString()).compareTo(BigDecimal.ONE) == 0;
        if (per != null && !singleDose) {
            strength += " / " + plain(per) + " " + unit(component.get("per_unit"), units);
        }
        return strength;
    }

    private static String fold(String text) {
        return text.strip().toLowerCase(Locale.forLanguageTag("tr-TR")).replace('ı', 'i');
    }

    private static String plain(Object value) {
        return new BigDecimal(value.toString()).stripTrailingZeros().toPlainString();
    }

    private static String unit(Object raw, Map<String, String> units) {
        return units.get(raw.toString().strip().toLowerCase(Locale.ROOT));
    }

    /** Copies S01 with a documented approval of every stored status; no routes are copied. */
    private long fixture(String name, String status, String nameStatus, String formStatus, String ingredientStatus) {
        long id = unreviewedFixture(name, status, nameStatus, formStatus, ingredientStatus);
        review(id, "2026-12-11", "APPROVED", ALL_REVIEWED_FIELDS);
        return id;
    }

    private static final String[] ALL_REVIEWED_FIELDS =
            {"record", "product_name", "pharmaceutical_form", "routes", "active_ingredients"};

    private void review(long id, String date, String outcome, String... fields) {
        jdbc.update("""
            INSERT INTO validation_record (medication_id, dataset_version_id, reviewer, review_date, outcome, checked_fields)
            SELECT medication_id, dataset_version_id, 'SCRUM-113 test', ?, ?, CAST(? AS JSON)
            FROM medication_product WHERE medication_id = ?
            """, date, outcome, JsonPath.parse(List.of(fields)).jsonString(), id);
    }

    /** Copies the S01 product shape under new statuses without inheriting its review history. */
    private long unreviewedFixture(String name, String status, String nameStatus, String formStatus, String ingredientStatus) {
        Map<String, Object> source = jdbc.queryForMap("""
            SELECT p.* FROM medication_product p JOIN sample_medication_import si ON si.medication_id = p.medication_id
            WHERE si.sample_id = 'S01'
            """);
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                INSERT INTO medication_product(product_name, form_id, is_combination, primary_source_id,
                  name_status, form_status, route_status, validation_status, last_review_date, dataset_version_id)
                VALUES (?, ?, ?, ?, ?, ?, 'VERIFIED', ?, '2026-12-11', ?)
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, name);
            statement.setObject(2, source.get("form_id"));
            statement.setObject(3, source.get("is_combination"));
            statement.setObject(4, source.get("primary_source_id"));
            statement.setString(5, nameStatus);
            statement.setString(6, formStatus);
            statement.setString(7, status);
            statement.setObject(8, source.get("dataset_version_id"));
            return statement;
        }, key);
        long id = key.getKey().longValue();
        jdbc.update("INSERT INTO medication_source SELECT ?, source_id FROM medication_source WHERE medication_id=?",
                id, source.get("medication_id"));
        jdbc.update("""
            INSERT INTO medication_active_ingredient(medication_id, ingredient_id, strength_value, strength_unit_id,
              per_value, per_unit_id, concentration_basis, strength_basis_ingredient_id, strength_text_source,
              normalized_strength, source_id, source_section, source_excerpt_tr, verification_status, dataset_version_id)
            SELECT ?, ingredient_id, strength_value, strength_unit_id, per_value, per_unit_id, concentration_basis,
              strength_basis_ingredient_id, strength_text_source, normalized_strength, source_id, source_section,
              source_excerpt_tr, ?, dataset_version_id FROM medication_active_ingredient WHERE medication_id=?
            """, id, ingredientStatus, source.get("medication_id"));
        return id;
    }
}
