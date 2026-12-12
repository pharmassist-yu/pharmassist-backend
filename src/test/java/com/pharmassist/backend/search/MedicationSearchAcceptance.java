package com.pharmassist.backend.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the 20 SCRUM-119 samples after the SCRUM-111 import and documented review
 * (scripts/scrum-119-reviews.sql). Surefire's default includes do not match this class, so it runs
 * only when named explicitly by scripts/verify-privilege-separation.ps1 -DataRepository.
 */
@IsolatedDatabaseTest
@AutoConfigureMockMvc
@Transactional
class MedicationSearchAcceptance {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired MedicationSearchRepository repository;

    @Test
    void allTwentyOriginalSamplesRetainFieldsStatusesAndAreSearchable() throws Exception {
        String source = System.getenv("PHARMASSIST_SCRUM112_SAMPLES");
        assertThat(source).as("original pinned sample directory from the isolated fixture runner").isNotBlank();
        List<Path> files;
        try (var paths = Files.list(Path.of(source))) {
            files = paths.filter(path -> path.getFileName().toString().matches("S[0-9]+\\.json")).sorted().toList();
        }
        assertThat(files).hasSize(20);
        // Exported by the importer's unit() function, not a second alias registry.
        String unitCodes = System.getenv("PHARMASSIST_IMPORTER_UNIT_CODES");
        assertThat(unitCodes).as("unit codes exported from the importer by the isolated fixture runner").isNotBlank();
        Map<String, String> canonicalUnits = JsonPath.parse(Files.readString(Path.of(unitCodes))).read("$");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sample_medication_import", Integer.class)).isEqualTo(20);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM medication_product", Integer.class)).isEqualTo(20);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM medication_active_ingredient", Integer.class)).isEqualTo(29);
        Set<String> searchableIds = new HashSet<>();
        int ingredients = 0;
        for (Path file : files) {
            DocumentContext original = JsonPath.parse(Files.readString(file));
            String sampleId = original.read("$.sample_id");
            Map<String, Object> product = jdbc.queryForMap("""
                SELECT p.*, f.name_tr AS form_name FROM sample_medication_import si
                JOIN medication_product p ON p.medication_id = si.medication_id
                JOIN pharmaceutical_form f ON f.form_id = p.form_id WHERE si.sample_id = ?
                """, sampleId);
            String id = product.get("medication_id").toString();
            String name = original.read("$.product_name");
            assertThat(product.get("product_name")).isEqualTo(name);
            // The original importer shares case-folded form lookups, retaining the first display label.
            assertThat(product.get("form_name").toString().toLowerCase(Locale.ROOT))
                    .isEqualTo(original.read("$.pharmaceutical_form", String.class).toLowerCase(Locale.ROOT));
            // The importer stores DRAFT/UNVERIFIED; the documented review sets the sample's own statuses.
            assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM validation_record WHERE medication_id = ? AND outcome = 'APPROVED'
                  AND JSON_CONTAINS(checked_fields, JSON_ARRAY('product_name', 'pharmaceutical_form', 'active_ingredients'))
                """, Integer.class, product.get("medication_id"))).as(sampleId + ": documented review").isEqualTo(1);
            for (String field : List.of("validation_status", "name_status", "form_status", "route_status")) {
                assertThat(product.get(field)).as(sampleId + ":" + field)
                        .isEqualTo(original.read("$.validation." + field, String.class));
            }
            List<Map<String, Object>> originalIngredients = original.read("$.active_ingredients");
            List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT a.name_tr, i.strength_value, su.code AS strength_unit, i.per_value,
                       pu.code AS per_unit, i.concentration_basis, i.verification_status
                FROM medication_active_ingredient i JOIN active_ingredient a ON a.ingredient_id = i.ingredient_id
                JOIN unit su ON su.unit_id = i.strength_unit_id
                LEFT JOIN unit pu ON pu.unit_id = i.per_unit_id WHERE i.medication_id = ?
                """, product.get("medication_id"));
            assertThat(rows).hasSize(originalIngredients.size());
            ingredients += rows.size();
            for (Map<String, Object> component : originalIngredients) {
                Map<String, Object> row = rows.stream().filter(value -> MedicationSearchText.fold(value.get("name_tr").toString())
                        .equals(MedicationSearchText.fold(component.get("name").toString()))).findFirst().orElseThrow();
                assertThat((BigDecimal) row.get("strength_value")).isEqualByComparingTo(component.get("strength_value").toString());
                assertThat(row.get("strength_unit")).isEqualTo(canonicalUnits.get(component.get("strength_unit").toString().strip().toLowerCase(Locale.ROOT)));
                assertThat(row.get("verification_status")).isEqualTo(component.get("verification_status"));
                assertThat(row.get("concentration_basis")).isEqualTo(component.get("concentration_basis"));
                if (component.get("per_value") != null) {
                    assertThat((BigDecimal) row.get("per_value")).isEqualByComparingTo(component.get("per_value").toString());
                    assertThat(row.get("per_unit")).isEqualTo(canonicalUnits.get(component.get("per_unit").toString().strip().toLowerCase(Locale.ROOT)));
                } else {
                    assertThat(row.get("per_value")).isNull();
                    assertThat(row.get("per_unit")).isNull();
                }
            }
            var firstLetters = Pattern.compile("[a-zA-ZçğıöşüÇĞİÖŞÜ]{2,}").matcher(name);
            assertThat(firstLetters.find()).isTrue();
            DocumentContext response = search(firstLetters.group(), "name", "nameAsc");
            List<Map<String, Object>> items = response.read("$.items");
            assertThat(items).anySatisfy(item -> {
                assertThat(item.get("id")).isEqualTo(id);
                assertThat(item.get("name")).isEqualTo(name);
                assertThat(item.get("pharmaceuticalForm")).isEqualTo(product.get("form_name"));
                assertThat((List<?>) item.get("activeIngredients")).hasSize(rows.size());
                assertThat(item.get("strength")).isInstanceOf(String.class);
                searchableIds.add(id);
            });
            assertThat((Integer) response.read("$.totalCount")).isEqualTo(items.size());
            assertThat(response.<Map<String, Object>>read("$"))
                    .containsOnlyKeys("items", "totalCount", "query", "filter", "sortBy")
                    .containsEntry("query", firstLetters.group()).containsEntry("filter", "name")
                    .containsEntry("sortBy", "nameAsc");
        }
        assertThat(ingredients).isEqualTo(29);
        assertThat(searchableIds).hasSize(20);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM medication_product WHERE validation_status='DRAFT'", Integer.class)).isEqualTo(20);
    }

    @Test
    void partialNameAndIngredientQueriesDoNotDuplicateCombinationProducts() throws Exception {
        DocumentContext byName = search("augment", "name", "relevance");
        DocumentContext byIngredient = search("amoksi", "activeIngredient", "relevance");
        assertThat((Integer) byName.read("$.totalCount")).isEqualTo(3);
        List<Map<String, Object>> items = byIngredient.read("$.items");
        assertThat(items).hasSize(3);
        assertThat(items.stream().map(item -> item.get("id")).toList()).doesNotHaveDuplicates();
        assertThat(items).allSatisfy(item -> assertThat((List<?>) item.get("activeIngredients")).hasSize(2));
        assertThat(new HashSet<>(byName.<List<String>>read("$.items[*].id")))
                .isEqualTo(new HashSet<>(byIngredient.<List<String>>read("$.items[*].id")));
        assertThat((Integer) search("amoksi", "name", "relevance").read("$.totalCount")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ibuprofen", "İBUPROFEN", "IBUPROFEN", "ıbuprofen"})
    void turkishIngredientCaseAndDotVariantsMatchRealSamples(String query) throws Exception {
        assertThat((Integer) search(query, "activeIngredient", "relevance").read("$.totalCount")).isEqualTo(2);
    }

    @Test
    void turkishAccentsAndWhitespaceMatchOnBothSides() throws Exception {
        Set<String> dotted = new HashSet<>(search("PEDİFEN", "name", "relevance").read("$.items[*].id"));
        assertThat(new HashSet<>(search("pedifen", "name", "relevance").<List<String>>read("$.items[*].id"))).isEqualTo(dotted);
        assertThat((Integer) search("psodoefedrin hidroklorur", "activeIngredient", "relevance").read("$.totalCount")).isPositive();
        fixture("SCRUM   BOŞLUK\tTablet", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        assertThat((Integer) search("  scrum\n boşluk  ", "name", "relevance").read("$.totalCount")).isEqualTo(1);
    }

    @Test
    void storedTurkishLettersAndIngredientWhitespaceUseTheSameSearchFold() throws Exception {
        long product = fixture("  SÖĞÜŞ ÇİĞ  Iİıi  ", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        assertThat(search("sogus cig iiii", "name", "relevance").<List<String>>read("$.items[*].id"))
                .containsExactly(Long.toString(product));
        GeneratedKeyHolder ingredient = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("INSERT INTO active_ingredient(standard_name,name_tr) VALUES (?,?)", Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, "scrum112 whitespace edge");
            statement.setString(2, "ETKEN\t  MADDE\uFEFF");
            return statement;
        }, ingredient);
        jdbc.update("UPDATE medication_active_ingredient SET ingredient_id=? WHERE medication_id=?", ingredient.getKey(), product);
        assertThat(search("etken madde", "activeIngredient", "relevance").<List<String>>read("$.items[*].id"))
                .containsExactly(Long.toString(product));
    }

    @Test
    void sameNameStrengthAndFormVariantsRemainSeparate() throws Exception {
        long first = fixture("SCRUM VARIANT", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        fixture("SCRUM VARIANT", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S02", true);
        long third = fixture("SCRUM VARIANT", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        jdbc.update("UPDATE medication_active_ingredient SET strength_value=1000, normalized_strength=1000 WHERE medication_id=?", third);
        List<Map<String, Object>> items = search("scrum variant", "name", "relevance").read("$.items");
        assertThat(items).hasSize(3);
        assertThat(items.stream().map(item -> item.get("id")).toList()).doesNotHaveDuplicates().contains(Long.toString(first));
        assertThat(items.stream().map(item -> item.get("strength")).toList()).containsExactlyInAnyOrder("500 mg", "1000 mg", "120 mg / 5 mL");
        assertThat(items.stream().map(item -> item.get("pharmaceuticalForm")).distinct().toList()).hasSize(2);
    }

    @Test
    void perUnitDoseWithMultipleUnitsRetainsTheVerifiedDenominator() throws Exception {
        long id = fixture("Strength two units", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        jdbc.update("UPDATE medication_active_ingredient SET per_value=2, normalized_strength=250 WHERE medication_id=?", id);
        assertThat(search("strength two units", "name", "relevance").<List<String>>read("$.items[*].strength"))
                .containsExactly("500 mg / 2 tablet");
    }

    @Test
    void centralizedVisibilityIncludesOnlyReviewedStatesAndDraftFields() throws Exception {
        fixture("Visibility verified", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        fixture("Visibility draft", "DRAFT", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        long unrelatedRoute = fixture("Visibility route", "DRAFT", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        jdbc.update("UPDATE medication_product SET route_status='UNVERIFIED' WHERE medication_id=?", unrelatedRoute);
        fixture("Visibility rejected", "REJECTED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        fixture("Visibility withdrawn", "WITHDRAWN", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        fixture("Visibility review", "IN_REVIEW", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        fixture("Visibility name", "DRAFT", "UNVERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        fixture("Visibility form", "DRAFT", "VERIFIED", "AMBIGUOUS", "VERIFIED", "S01", true);
        fixture("Visibility ingredient", "DRAFT", "VERIFIED", "VERIFIED", "UNVERIFIED", "S01", true);
        fixture("Visibility absent", "DRAFT", "VERIFIED", "VERIFIED", "VERIFIED", "S01", false);
        assertThat(search("visibility", "name", "relevance").<List<String>>read("$.items[*].name"))
                .containsExactlyInAnyOrder("Visibility verified", "Visibility draft", "Visibility route");
        assertThat(search("parasetamol", "activeIngredient", "relevance").<List<String>>read("$.items[*].name"))
                .doesNotContain("Visibility rejected", "Visibility withdrawn", "Visibility ingredient", "Visibility absent");
    }

    @Test
    void storedVerifiedStatusesWithoutAnApprovedReviewAreNotTrusted() throws Exception {
        unreviewedFixture("Review missing verified", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        unreviewedFixture("Review missing draft", "DRAFT", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        long fieldsOnly = unreviewedFixture("Review missing record", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        review(fieldsOnly, "2026-12-11", "APPROVED", "product_name", "pharmaceutical_form", "active_ingredients");
        long noIngredients = unreviewedFixture("Review missing ingredients", "DRAFT", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        review(noIngredients, "2026-12-11", "APPROVED", "product_name", "pharmaceutical_form");
        assertThat((Integer) search("review missing", "name", "relevance").read("$.totalCount")).isZero();
    }

    @Test
    void laterRejectionSupersedesAnEarlierApproval() throws Exception {
        long draft = fixture("Review superseded draft", "DRAFT", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        review(draft, "2026-12-12", "REJECTED", "pharmaceutical_form");
        long verified = fixture("Review superseded record", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        review(verified, "2026-12-12", "NEEDS_CORRECTION", "record");
        long kept = fixture("Review superseded other", "DRAFT", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        review(kept, "2026-12-12", "REJECTED", "routes");
        assertThat(search("review superseded", "name", "relevance").<List<String>>read("$.items[*].name"))
                .containsExactly("Review superseded other");
    }

    @Test
    void verifiedIngredientStrengthNeedsAnApprovedIngredientReview() throws Exception {
        long recordOnly = unreviewedFixture("Strength unreviewed", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        review(recordOnly, "2026-12-11", "APPROVED", "record");
        long rejected = fixture("Strength rejected", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        review(rejected, "2026-12-12", "REJECTED", "active_ingredients");
        List<Map<String, Object>> items = search("strength", "name", "relevance").read("$.items");
        assertThat(items).filteredOn(item -> List.of("Strength unreviewed", "Strength rejected").contains(item.get("name")))
                .hasSize(2).allSatisfy(item -> {
                    assertThat((List<?>) item.get("activeIngredients")).hasSize(1);
                    assertThat(item).doesNotContainKey("strength");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNVERIFIED", "AMBIGUOUS"})
    void unverifiedOrAmbiguousStrengthIsOmittedForReviewedProducts(String ingredientStatus) throws Exception {
        fixture("Strength withheld", "VERIFIED", "VERIFIED", "VERIFIED", ingredientStatus, "S01", true);
        List<Map<String, Object>> items = search("strength withheld", "name", "relevance").read("$.items");
        assertThat(items).singleElement().satisfies(item -> {
            assertThat(item).doesNotContainKey("strength");
            assertThat((List<?>) item.get("activeIngredients")).hasSize(1);
        });
    }

    @Test
    void partlyVerifiedCombinationDoesNotPresentAnIncompleteDose() throws Exception {
        long id = fixture("Strength combination", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S03", true);
        jdbc.update("UPDATE medication_active_ingredient SET verification_status='UNVERIFIED' WHERE medication_id=? ORDER BY ingredient_id LIMIT 1", id);
        Map<String, Object> item = search("strength combination", "name", "relevance").<List<Map<String, Object>>>read("$.items").getFirst();
        assertThat((List<?>) item.get("activeIngredients")).hasSize(3);
        assertThat(item).doesNotContainKey("strength");
    }

    @Test
    void missingIngredientsNeverProduceAnEmptyVerifiedStrength() throws Exception {
        fixture("Strength missing", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", false);
        Map<String, Object> item = search("strength missing", "name", "relevance").<List<Map<String, Object>>>read("$.items").getFirst();
        assertThat((List<?>) item.get("activeIngredients")).isEmpty();
        assertThat(item).doesNotContainKey("strength");
    }

    @Test
    void literalPercentDoesNotBecomeAWildcardAndOtherMetacharactersAreEscaped() throws Exception {
        long percent = fixture("Literal % Tablet", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        fixture("Literal X Tablet", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        assertThat(search("Literal %", "name", "relevance").<List<String>>read("$.items[*].id")).containsExactly(Long.toString(percent));
        long underscore = fixture("Literal_under", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        fixture("LiteralXunder", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        long slash = fixture("Literal\\slash", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        // Defense in depth below HTTP validation: these two characters are rejected by the mock allowlist.
        assertThat(repository.find(new MedicationSearchRequest("Literal_", MedicationSearchRequest.Filter.NAME, MedicationSearchRequest.Sort.RELEVANCE)))
                .extracting(MedicationSearchResponse.Item::id).containsExactly(Long.toString(underscore));
        assertThat(repository.find(new MedicationSearchRequest("Literal\\", MedicationSearchRequest.Filter.NAME, MedicationSearchRequest.Sort.RELEVANCE)))
                .extracting(MedicationSearchResponse.Item::id).containsExactly(Long.toString(slash));
    }

    @Test
    void turkishNameSortAndRelevanceOrderAreAppliedByEndpoint() throws Exception {
        fixture("Sort Çay", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        fixture("Sort Can", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        fixture("Sort Şal", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        assertThat(search("sort", "name", "nameAsc").<List<String>>read("$.items[*].name")).containsExactly("Sort Can", "Sort Çay", "Sort Şal");
        assertThat(search("sort", "name", "nameDesc").<List<String>>read("$.items[*].name")).containsExactly("Sort Şal", "Sort Çay", "Sort Can");
        fixture("Parasetamol Alias", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        fixture("Z Alias Parasetamol", "VERIFIED", "VERIFIED", "VERIFIED", "VERIFIED", "S01", true);
        assertThat(search("parasetamol", "name", "relevance").<List<String>>read("$.items[*].name"))
                .containsExactly("Parasetamol Alias", "Z Alias Parasetamol");
    }

    @ParameterizedTest
    @CsvSource({"'',empty", "a,too-short", "1a,too-short", "500,digits-only", "pa_,invalid-chars", "pa\\,invalid-chars", "pa',invalid-chars"})
    void invalidQueriesReturnConsistentErrors(String query, String reason) throws Exception {
        mvc.perform(get("/api/medications/search").param("query", query))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.parameter").value("query")).andExpect(jsonPath("$.reason").value(reason));
    }

    @Test
    void missingLongAndRepeatedParametersAreBadRequests() throws Exception {
        mvc.perform(get("/api/medications/search")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.reason").value("empty"));
        mvc.perform(get("/api/medications/search").param("query", "a".repeat(101)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.reason").value("too-long"));
        mvc.perform(get("/api/medications/search").param("query", "parol", "abilify"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mvc.perform(get("/api/medications/search").param("query", "parol").param("limit", "10"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    @Test
    void invalidFilterAndSortCannotEnterSql() throws Exception {
        mvc.perform(get("/api/medications/search").param("query", "parol").param("filter", "name OR 1=1"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FILTER"));
        mvc.perform(get("/api/medications/search").param("query", "parol").param("sortBy", "name; DROP TABLE medication_product"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_SORT_BY"));
    }

    @Test
    void defaultsAndEmptyResultsHaveTheRequestedWireShape() throws Exception {
        mvc.perform(get("/api/medications/search").param("query", "missingmedicationxyz"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty()).andExpect(jsonPath("$.totalCount").value(0));
        String defaults = mvc.perform(get("/api/medications/search").param("query", "parol")).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.parse(defaults).<List<String>>read("$.items[*].id"))
                .isEqualTo(search("parol", "name", "relevance").read("$.items[*].id", List.class));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sample_medication_import", Integer.class)).isEqualTo(20);
    }

    private DocumentContext search(String query, String filter, String sort) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/medications/search").param("query", query).param("filter", filter).param("sortBy", sort);
        return JsonPath.parse(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    /** A product whose stored statuses are backed by one documented APPROVED review of every field. */
    private long fixture(String name, String status, String nameStatus, String formStatus,
            String ingredientStatus, String sourceSample, boolean withIngredients) {
        long id = unreviewedFixture(name, status, nameStatus, formStatus, ingredientStatus, sourceSample, withIngredients);
        review(id, "2026-12-11", "APPROVED", ALL_REVIEWED_FIELDS);
        return id;
    }

    private static final String[] ALL_REVIEWED_FIELDS =
            {"record", "product_name", "pharmaceutical_form", "routes", "active_ingredients"};

    private void review(long medicationId, String date, String outcome, String... fields) {
        jdbc.update("""
            INSERT INTO validation_record (medication_id, dataset_version_id, reviewer, review_date, outcome, checked_fields)
            SELECT medication_id, dataset_version_id, 'SCRUM-112 test', ?, ?, CAST(? AS JSON)
            FROM medication_product WHERE medication_id = ?
            """, date, outcome, JsonPath.parse(List.of(fields)).jsonString(), medicationId);
    }

    private long unreviewedFixture(String name, String status, String nameStatus, String formStatus,
            String ingredientStatus, String sourceSample, boolean withIngredients) {
        Map<String, Object> source = jdbc.queryForMap("""
            SELECT p.* FROM medication_product p JOIN sample_medication_import si ON si.medication_id=p.medication_id
            WHERE si.sample_id=?
            """, sourceSample);
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                INSERT INTO medication_product(product_name, form_id, is_combination, primary_source_id,
                  name_status, form_status, route_status, validation_status, last_review_date, dataset_version_id)
                VALUES (?, ?, ?, ?, ?, ?, 'VERIFIED', ?, '2026-12-11', ?)
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, name); statement.setObject(2, source.get("form_id"));
            statement.setObject(3, source.get("is_combination")); statement.setObject(4, source.get("primary_source_id"));
            statement.setString(5, nameStatus); statement.setString(6, formStatus); statement.setString(7, status);
            statement.setObject(8, source.get("dataset_version_id"));
            return statement;
        }, key);
        long id = key.getKey().longValue();
        jdbc.update("INSERT INTO medication_source SELECT ?, source_id FROM medication_source WHERE medication_id=?", id, source.get("medication_id"));
        if (withIngredients) jdbc.update("""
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
