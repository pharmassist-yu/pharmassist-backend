package com.pharmassist.backend.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import com.pharmassist.backend.search.MedicationSearchRequest.Filter;
import com.pharmassist.backend.search.MedicationSearchRequest.InvalidInput;
import com.pharmassist.backend.search.MedicationSearchRequest.Sort;
import com.pharmassist.backend.search.MedicationSearchResponse.Item;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** Pure contract/policy checks; no Spring context, datasource, fixture or network is used. */
class MedicationSearchUnitTest {

    @Test
    void databaseFailureReturnsOnlyASafeServiceUnavailableResponse() throws Exception {
        MedicationSearchService failed = new MedicationSearchService(null) {
            @Override
            MedicationSearchResponse search(MedicationSearchRequest request) {
                throw new org.springframework.dao.DataAccessResourceFailureException("synthetic internal SQL detail");
            }
        };
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(new MedicationSearchController(failed)).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/medications/search").param("query", "parol"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isServiceUnavailable())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("SEARCH_UNAVAILABLE"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("synthetic internal SQL detail"))));
    }

    @ParameterizedTest
    @MethodSource("normalizedInputs")
    void inputWhitespaceIsNormalizedWithoutChangingDisplayedCharacters(String input, String expected) {
        assertThat(MedicationSearchText.normalizeInput(input)).isEqualTo(expected);
    }

    static Stream<Arguments> normalizedInputs() {
        return Stream.of(
                Arguments.of(null, ""),
                Arguments.of("", ""),
                Arguments.of(" \t\n\u00a0\uFEFF ", ""),
                Arguments.of(" \tİLAÇ\n  500\tmg ", "İLAÇ 500 mg"),
                Arguments.of("Parol\u00a0\u2003500 mg", "Parol 500 mg"),
                Arguments.of("\uFEFFŞİŞE\uFEFF", "ŞİŞE"),
                Arguments.of("I\u0307LAÇ", "I\u0307LAÇ"));
    }

    @ParameterizedTest
    @MethodSource("foldedText")
    void textFoldMatchesTheClientsBroadTurkishAndAccentMatching(String input, String expected) {
        assertThat(MedicationSearchText.fold(input)).isEqualTo(expected);
    }

    static Stream<Arguments> foldedText() {
        return Stream.of(
                Arguments.of("I İ ı i", "i i i i"),
                Arguments.of("ÇĞÖŞÜçğöşü", "cgosucgosu"),
                Arguments.of("  ŞİŞE\u00a0ÖĞÜN\tÇÖZELTİ ", "sise ogun cozelti"),
                Arguments.of("İLAÇ 500 MG", "ilac 500 mg"),
                Arguments.of("I\u0307LAC\u0327", "ilac"),
                Arguments.of("O\u0308G\u0306U\u0308N", "ogun"),
                Arguments.of("PaRoL", "parol"),
                Arguments.of(null, ""));
    }

    @ParameterizedTest
    @ValueSource(strings = { "ab", "a2b", "50 mg", "İLAÇ 500 mg/ml + B12 (tablet), %5 & XR-2.0 / A" })
    void validQueriesKeepTheirOriginalCaseAndUseTheMockDefaults(String query) {
        MedicationSearchRequest request = MedicationSearchRequest.parse(query, null, null);
        assertThat(request.query()).isEqualTo(query);
        assertThat(request.filter()).isEqualTo(Filter.NAME);
        assertThat(request.sortBy()).isEqualTo(Sort.RELEVANCE);
    }

    @Test
    void normalizationPrecedesRequestValidationAndTheHundredCharacterBoundaryIsInclusive() {
        assertThat(MedicationSearchRequest.parse(" \tPAROL\n500\u00a0mg ", null, null).query())
                .isEqualTo("PAROL 500 mg");
        String maximum = "a".repeat(100);
        assertThat(MedicationSearchRequest.parse(" " + maximum + " ", null, null).query()).isEqualTo(maximum);
    }

    @ParameterizedTest
    @MethodSource("explicitOptions")
    void allDocumentedFilterAndSortValuesAreAccepted(String filter, String sort, Filter expectedFilter, Sort expectedSort) {
        MedicationSearchRequest request = MedicationSearchRequest.parse("parol", filter, sort);
        assertThat(request.filter()).isEqualTo(expectedFilter);
        assertThat(request.sortBy()).isEqualTo(expectedSort);
    }

    static Stream<Arguments> explicitOptions() {
        return Stream.of(
                Arguments.of("name", "relevance", Filter.NAME, Sort.RELEVANCE),
                Arguments.of("name", "nameAsc", Filter.NAME, Sort.NAME_ASC),
                Arguments.of("name", "nameDesc", Filter.NAME, Sort.NAME_DESC),
                Arguments.of("activeIngredient", "relevance", Filter.ACTIVE_INGREDIENT, Sort.RELEVANCE),
                Arguments.of("activeIngredient", "nameAsc", Filter.ACTIVE_INGREDIENT, Sort.NAME_ASC),
                Arguments.of("activeIngredient", "nameDesc", Filter.ACTIVE_INGREDIENT, Sort.NAME_DESC));
    }

    @ParameterizedTest
    @MethodSource("invalidQueries")
    void queryFailuresExposeTheSpecificContractReason(String query, String reason) {
        assertInputFailure(query, null, null, "INVALID_QUERY", "query", reason);
    }

    static Stream<Arguments> invalidQueries() {
        return Stream.of(
                Arguments.of(null, "empty"),
                Arguments.of("", "empty"),
                Arguments.of(" \t\u00a0\n", "empty"),
                Arguments.of("123", "digits-only"),
                Arguments.of("12 3%", "digits-only"),
                Arguments.of("p", "too-short"),
                Arguments.of("a12", "too-short"),
                Arguments.of("%%", "too-short"),
                Arguments.of("pa_ra", "invalid-chars"),
                Arguments.of("pa\\ra", "invalid-chars"),
                Arguments.of("pa'ra", "invalid-chars"),
                Arguments.of("pa\"ra", "invalid-chars"),
                Arguments.of("pa<script>", "invalid-chars"),
                Arguments.of("pa;drop", "invalid-chars"),
                Arguments.of("café", "invalid-chars"),
                Arguments.of("I\u0307laç", "invalid-chars"),
                Arguments.of("pa🙂", "invalid-chars"),
                Arguments.of("ab".repeat(51) + "_", "invalid-chars"),
                Arguments.of("a".repeat(101), "too-long"),
                Arguments.of("1".repeat(101), "too-long"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "NAME", "activeingredient", "unknown" })
    void unknownOrMisCasedFilterValuesAreRejected(String filter) {
        assertInputFailure("parol", filter, null, "INVALID_FILTER", "filter", "unsupported");
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "Relevance", "name_asc", "unknown" })
    void unknownOrMisCasedSortValuesAreRejected(String sort) {
        assertInputFailure("parol", null, sort, "INVALID_SORT_BY", "sortBy", "unsupported");
    }

    @Test
    void queryValidationPrecedesFilterAndFilterPrecedesSort() {
        assertInputFailure("pa_ra", "unknown", "unknown", "INVALID_QUERY", "query", "invalid-chars");
        assertInputFailure("parol", "unknown", "unknown", "INVALID_FILTER", "filter", "unsupported");
        assertInputFailure("parol", "name", "unknown", "INVALID_SORT_BY", "sortBy", "unsupported");
    }

    @ParameterizedTest
    @MethodSource("literalLikePatterns")
    void likePatternsEscapeWildcardsAndTheChosenEscapeCharacterWhileKeepingBackslashLiteral(String query, String expected) {
        assertThat(MedicationSearchText.likePattern(query)).isEqualTo(expected);
    }

    static Stream<Arguments> literalLikePatterns() {
        return Stream.of(
                Arguments.of("parol", "%parol%"),
                Arguments.of("%", "%!%%"),
                Arguments.of("_", "%!_%"),
                Arguments.of("!", "%!!%"),
                Arguments.of("\\", "%\\%"),
                Arguments.of("pa%_!\\", "%pa!%!_!!\\%"));
    }

    @ParameterizedTest
    @MethodSource("relevanceScores")
    void relevanceUsesNamePrefixThenIngredientPrefixThenNameContainsThenIngredientContains(
            String name, List<String> ingredients, String query, int expected) {
        assertThat(MedicationSearchService.relevance(item("1", name, ingredients), query)).isEqualTo(expected);
    }

    static Stream<Arguments> relevanceScores() {
        return Stream.of(
                Arguments.of("Parol", List.of("Other"), "parol", 4),
                Arguments.of("Parol Plus", List.of("Parasetamol"), "par", 4),
                Arguments.of("NeoParol", List.of("Parasetamol"), "par", 3),
                Arguments.of("NeoParol", List.of("Other"), "par", 2),
                Arguments.of("Other", List.of("Sodyum parasetamol"), "par", 1),
                Arguments.of("Other", List.of("Different"), "par", 0),
                Arguments.of("IŞIK ÇÖZELTİ", List.of("Other"), "ışık", 4));
    }

    @ParameterizedTest
    @EnumSource(Filter.class)
    void relevanceRankingIsIndependentOfTheSearchFilter(Filter filter) {
        List<Item> input = List.of(
                item("4", "Different", List.of("NeoParol")),
                item("3", "NeoParol", List.of("Different")),
                item("2", "Different", List.of("Parasetamol")),
                item("1", "Parol", List.of("Different")));
        var request = new MedicationSearchRequest("par", filter, Sort.RELEVANCE);
        assertThat(sorted(input, request)).extracting(Item::id).containsExactly("1", "2", "3", "4");
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void nameSortingUsesTheTurkishAlphabetIncludingDottedAndDotlessI(boolean descending) {
        List<String> expected = new ArrayList<>(List.of("Cem", "Çiçek", "Gül", "Ğev", "Işık", "İlaç",
                "Oral", "Ödem", "Sarı", "Şifa", "Umut", "Üzüm"));
        List<Item> shuffled = List.of(item("1", "Üzüm"), item("2", "Çiçek"), item("3", "Işık"),
                item("4", "İlaç"), item("5", "Şifa"), item("6", "Gül"), item("7", "Ödem"),
                item("8", "Oral"), item("9", "Sarı"), item("10", "Cem"), item("11", "Ğev"), item("12", "Umut"));
        if (descending) Collections.reverse(expected);
        var request = new MedicationSearchRequest("il", Filter.NAME, descending ? Sort.NAME_DESC : Sort.NAME_ASC);
        assertThat(sorted(shuffled, request)).extracting(Item::name).containsExactlyElementsOf(expected);
    }

    @ParameterizedTest
    @EnumSource(Sort.class)
    void sameNameVariantsRemainSeparateAndHaveStableNumericIdTies(Sort sort) {
        List<Item> variants = List.of(
                new Item("10", "Aynı İlaç", List.of("Bileşen"), "10 mg", "Tablet"),
                new Item("2", "Aynı İlaç", List.of("Bileşen"), "20 mg", "Kapsül"),
                new Item("1", "Aynı İlaç", List.of("Bileşen"), null, "Çözelti"));
        var request = new MedicationSearchRequest("aynı", Filter.NAME, sort);
        assertThat(sorted(variants, request)).extracting(Item::id).containsExactly("1", "2", "10");
        assertThat(sorted(variants, request)).hasSize(3);
    }

    @Test
    void canonicallyEquivalentDatabaseNamesUseTheNumericIdTieWithoutChangingDisplayedNames() {
        List<Item> items = List.of(item("10", "İlaç"), item("2", "I\u0307laç"));
        var request = new MedicationSearchRequest("ilaç", Filter.NAME, Sort.NAME_ASC);
        assertThat(sorted(items, request)).extracting(Item::id).containsExactly("2", "10");
        assertThat(sorted(items, request)).extracting(Item::name).containsExactly("I\u0307laç", "İlaç");
    }

    @Test
    void storedVerifiedStatusesAreGatedByTheScrum111ReviewKeys() {
        for (String key : List.of("record", "product_name", "pharmaceutical_form", "active_ingredients")) {
            assertThat(MedicationSearchPolicy.PRODUCT_PREDICATE).contains("JSON_QUOTE('" + key + "')");
        }
        assertThat(MedicationSearchPolicy.PRODUCT_PREDICATE).doesNotContain("'routes'")
                .contains("ORDER BY r.review_date DESC, r.validation_id DESC LIMIT 1")
                .contains("r.dataset_version_id = p.dataset_version_id");
        assertThat(MedicationSearchPolicy.INGREDIENT_STATUS).contains("JSON_QUOTE('active_ingredients')")
                .contains("THEN 'UNVERIFIED'");
    }

    @ParameterizedTest
    @MethodSource("strengthVerificationCases")
    void strengthRequiresANonemptySetOfExactlyVerifiedComponentStatuses(List<String> statuses, boolean expected) {
        assertThat(MedicationSearchPolicy.mayReturnStrength(statuses)).isEqualTo(expected);
    }

    static Stream<Arguments> strengthVerificationCases() {
        return Stream.of(
                Arguments.of(List.of(), false),
                Arguments.of(List.of("VERIFIED"), true),
                Arguments.of(List.of("VERIFIED", "VERIFIED"), true),
                Arguments.of(List.of("UNVERIFIED"), false),
                Arguments.of(List.of("AMBIGUOUS"), false),
                Arguments.of(List.of("VERIFIED", "UNVERIFIED"), false),
                Arguments.of(List.of("VERIFIED", "AMBIGUOUS"), false),
                Arguments.of(Collections.singletonList(null), false),
                Arguments.of(Arrays.asList("VERIFIED", null), false),
                Arguments.of(List.of("verified"), false),
                Arguments.of(List.of(""), false),
                Arguments.of(List.of(" VERIFIED"), false));
    }

    @Test
    void unknownStrengthIsOmittedFromTheJsonContractInsteadOfBeingMislabelledAsVerified() throws Exception {
        var response = new MedicationSearchResponse(List.of(item("1", "İlaç")), 1, "ilaç", "name", "relevance");
        var json = JsonMapper.builder().build().readTree(JsonMapper.builder().build().writeValueAsString(response));
        assertThat(json.has("items")).isTrue();
        assertThat(json.get("totalCount").intValue()).isEqualTo(1);
        assertThat(json.get("query").textValue()).isEqualTo("ilaç");
        assertThat(json.get("filter").textValue()).isEqualTo("name");
        assertThat(json.get("sortBy").textValue()).isEqualTo("relevance");
        assertThat(json.size()).isEqualTo(5);
        assertThat(json.get("items").get(0).has("strength")).isFalse();
        assertThat(json.get("items").get(0).get("pharmaceuticalForm").textValue()).isEqualTo("Tablet");
    }

    private static void assertInputFailure(String query, String filter, String sort, String code, String parameter, String reason) {
        assertThatThrownBy(() -> MedicationSearchRequest.parse(query, filter, sort)).isInstanceOf(InvalidInput.class)
                .satisfies(failure -> {
                    InvalidInput error = (InvalidInput) failure;
                    assertThat(error.code).isEqualTo(code);
                    assertThat(error.parameter).isEqualTo(parameter);
                    assertThat(error.reason).isEqualTo(reason);
                    assertThat(error.getMessage()).isNotBlank();
                });
    }

    private static Item item(String id, String name) {
        return item(id, name, List.of("Bileşen"));
    }

    private static Item item(String id, String name, List<String> ingredients) {
        return new Item(id, name, ingredients, null, "Tablet");
    }

    private static List<Item> sorted(List<Item> items, MedicationSearchRequest request) {
        return items.stream().sorted(MedicationSearchService.comparator(request)).toList();
    }
}
