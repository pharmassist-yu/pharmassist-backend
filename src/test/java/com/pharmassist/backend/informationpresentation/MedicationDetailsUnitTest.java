package com.pharmassist.backend.informationpresentation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import com.pharmassist.backend.informationpresentation.MedicationDetailsResponse.FieldVerification;
import com.pharmassist.backend.medication.MedicationCatalogRules;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;
import tools.jackson.databind.json.JsonMapper;

/** Pure contract checks; no Spring context, datasource, fixture or network is used. */
class MedicationDetailsUnitTest {

    @ParameterizedTest
    @ValueSource(strings = {"1", "42", "999999999999999999"})
    void positiveDecimalIdsAreAccepted(String raw) {
        assertThat(MedicationDetailsService.parseId(raw)).contains(Long.parseLong(raw));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "0", "-1", "+1", "01", "1.0", "1e3", "abc", "1 ", "١", "9999999999999999999"})
    void otherIdsAreRejectedBeforeAnyQuery(String raw) {
        assertThat(MedicationDetailsService.parseId(raw)).isEmpty();
        assertThat(MedicationDetailsService.parseId(null)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {"VERIFIED,verified", "UNVERIFIED,unverified", "AMBIGUOUS,unverified", "NULL,missing"})
    void fieldStatusesMapToTheClientVocabulary(String database, String client) {
        assertThat(MedicationDetailsService.field(database)).isEqualTo(client);
    }

    @ParameterizedTest
    @CsvSource({"VERIFIED,verified", "DRAFT,unverified", "IN_REVIEW,unverified"})
    void onlyFullyReviewedProductsAreVerifiedOverall(String database, String client) {
        assertThat(MedicationDetailsService.overall(database)).isEqualTo(client);
    }

    @Test
    void documentTypesUseTheClientLabels() {
        assertThat(MedicationDetailsService.documentType("SMPC_KUB")).isEqualTo("KÜB");
        assertThat(MedicationDetailsService.documentType("PIL_KT")).isEqualTo("KT");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
        "https://titck.gov.tr/storage/a.pdf,TİTCK",
        "https://www.titck.gov.tr/a.pdf,TİTCK",
        "HTTPS://TITCK.GOV.TR/a.pdf,TİTCK",
        "https://titck.gov.tr.example.org/a.pdf,NULL",
        "https://example.org/titck.gov.tr/a.pdf,NULL",
        "https://nottitck.gov.tr/a.pdf,NULL",
        "not a url,NULL",
        "NULL,NULL"})
    void publisherIsClaimedOnlyForTitckHosts(String url, String publisher) {
        assertThat(MedicationDetailsService.publisher(url)).isEqualTo(publisher);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
        "500.000000,mg,NULL,NULL,PER_UNIT_DOSE,500 mg",
        "250,mg,1,tablet,PER_UNIT_DOSE,250 mg",
        "500,mg,2,tablet,PER_UNIT_DOSE,500 mg / 2 tablet",
        "120,mg,5,mL,PER_VOLUME,120 mg / 5 mL",
        "1,mg,1,mL,PER_VOLUME,1 mg / 1 mL",
        "23.2,mg,1,g,PER_MASS,23.2 mg / 1 g"})
    void sharedStrengthFormatIsUsedByDetailsAndSearch(String value, String unit, String per, String perUnit,
            String basis, String expected) {
        assertThat(MedicationCatalogRules.strength(new BigDecimal(value), unit, per == null ? null : new BigDecimal(per),
                perUnit, basis)).isEqualTo(expected);
    }

    @Test
    void responseKeepsExplicitNullsForMissingClinicalContentAndOmitsUnknownPublisher() throws Exception {
        var response = new MedicationDetailsResponse("1", "İlaç", "unverified",
                new FieldVerification("verified", "verified", "missing"), List.of(), "Tablet", null,
                null, null, null, null, List.of(),
                List.of(new MedicationDetailsResponse.Source("7", "KT", null, "KT", null, "https://example.org", "unverified")));
        var json = JsonMapper.builder().build().readTree(JsonMapper.builder().build().writeValueAsString(response));
        for (String field : List.of("routeOfAdministration", "overview", "dosage", "commonSideEffects", "precautions")) {
            assertThat(json.has(field)).as(field).isTrue();
            assertThat(json.get(field).isNull()).as(field).isTrue();
        }
        assertThat(json.get("tags").isArray()).isTrue();
        assertThat(json.get("sources").get(0).has("publisher")).isFalse();
        assertThat(json.get("sources").get(0).has("lastUpdated")).isTrue();
    }

    @Test
    void controllerMapsInvalidAbsentAndFailedLookups() throws Exception {
        MockMvc empty = MockMvcBuilders.standaloneSetup(new MedicationDetailsController(stub(Optional.empty()))).build();
        empty.perform(get("/api/medications/{id}", "abc")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_MEDICATION_ID")).andExpect(jsonPath("$.reason").value("invalid"));
        empty.perform(get("/api/medications/{id}", "5")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEDICATION_NOT_FOUND")).andExpect(jsonPath("$.reason").value("not-found"));

        MedicationDetailsService failing = new MedicationDetailsService(null) {
            @Override
            Optional<MedicationDetailsResponse> find(long id) {
                throw new DataAccessResourceFailureException("synthetic internal SQL detail");
            }
        };
        MockMvcBuilders.standaloneSetup(new MedicationDetailsController(failing)).build()
                .perform(get("/api/medications/{id}", "5")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("DETAILS_UNAVAILABLE"))
                .andExpect(content().string(not(containsString("synthetic internal SQL detail"))));
    }

    @Test
    void transactionStartupFailureReturnsUnavailableWithoutInternalConnectionDetails() throws Exception {
        MedicationDetailsService failing = new MedicationDetailsService(null) {
            @Override
            Optional<MedicationDetailsResponse> find(long id) {
                throw new CannotCreateTransactionException("synthetic internal connection detail");
            }
        };
        MockMvcBuilders.standaloneSetup(new MedicationDetailsController(failing)).build()
                .perform(get("/api/medications/{id}", "5")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("DETAILS_UNAVAILABLE"))
                .andExpect(content().string(not(containsString("synthetic internal connection detail"))));
    }

    private static MedicationDetailsService stub(Optional<MedicationDetailsResponse> result) {
        return new MedicationDetailsService(null) {
            @Override
            Optional<MedicationDetailsResponse> find(long id) {
                return result;
            }
        };
    }
}
