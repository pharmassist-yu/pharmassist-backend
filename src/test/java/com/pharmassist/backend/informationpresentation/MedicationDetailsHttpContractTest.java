package com.pharmassist.backend.informationpresentation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import com.pharmassist.backend.auth.AuthSecurityTestSupport;
import com.pharmassist.backend.config.CorsConfig;
import com.pharmassist.backend.informationpresentation.MedicationDetailsResponse.ActiveIngredient;
import com.pharmassist.backend.informationpresentation.MedicationDetailsResponse.FieldVerification;
import com.pharmassist.backend.informationpresentation.MedicationDetailsResponse.Source;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * P-37a (SCRUM-121): HTTP-level contract of GET /api/medications/{id} with the service mocked.
 * Covers ID validation at the HTTP boundary, 404/400 bodies, UTF-8, null handling, methods and CORS.
 * It needs no database, so it runs under the default Surefire includes.
 */
@WebMvcTest(MedicationDetailsController.class)
@Import({ CorsConfig.class, AuthSecurityTestSupport.class })
class MedicationDetailsHttpContractTest {
    private static final String WEB_ORIGIN = "http://localhost:8081";

    @Autowired MockMvc mvc;
    @MockitoBean MedicationDetailsService service;

    private static MedicationDetailsResponse combination() {
        return new MedicationDetailsResponse("21", "Augmentin BID 1000 mg Film Tablet", "verified",
                new FieldVerification("verified", "verified", "unverified"),
                List.of(new ActiveIngredient("Amoksisilin", "875 mg", "verified"),
                        new ActiveIngredient("Klavulanik asit", "125 mg", "unverified")),
                "Film Tablet", "Oral yol", null, null, null, null, List.of(),
                List.of(new Source("5", "Augmentin KÜB", "TİTCK", "KÜB", "2025-03-01",
                        "https://titck.gov.tr/kub/augmentin.pdf", "verified")));
    }

    @Test
    void existingMedicationReturnsTheDocumentedStructure() throws Exception {
        when(service.find(21L)).thenReturn(Optional.of(combination()));

        mvc.perform(get("/api/medications/{id}", "21"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, org.hamcrest.Matchers.startsWith("application/json")))
                .andExpect(jsonPath("$.id").value("21"))
                .andExpect(jsonPath("$.name").value("Augmentin BID 1000 mg Film Tablet"))
                .andExpect(jsonPath("$.activeIngredients.length()").value(2))
                .andExpect(jsonPath("$.activeIngredients[1].verificationStatus").value("unverified"))
                .andExpect(jsonPath("$.fieldVerification.routeOfAdministration").value("unverified"))
                .andExpect(jsonPath("$.sources[0].documentType").value("KÜB"))
                // Missing clinical content is an explicit null, never an invented value.
                .andExpect(jsonPath("$.overview").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.dosage").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.commonSideEffects").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.precautions").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.tags").isEmpty());
    }

    @Test
    void turkishCharactersSurviveTheWireAsUtf8() throws Exception {
        when(service.find(21L)).thenReturn(Optional.of(combination()));

        var body = mvc.perform(get("/api/medications/21")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsByteArray();
        String text = new String(body, StandardCharsets.UTF_8);
        assertThat(text).contains("KÜB", "TİTCK").doesNotContain("�");
    }

    @Test
    void unknownIdIsNotFoundWithTheDocumentedBody() throws Exception {
        when(service.find(999L)).thenReturn(Optional.empty());

        mvc.perform(get("/api/medications/999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEDICATION_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("İlaç kaydı bulunamadı."))
                .andExpect(jsonPath("$.parameter").value("id"))
                .andExpect(jsonPath("$.reason").value("not-found"))
                .andExpect(jsonPath("$.length()").value(4));
    }

    // Raw characters go in as URI variables: the template is encoded exactly once, so the controller
    // receives the literal value (a pre-encoded "%20" would be double-encoded to "%2520" by MockMvc).
    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "+5", "1.5", "1e3", "abc", "007", "12345678901234567890", " ", "1 ", "0x10",
            "undefined", "null", "\u0966"})
    void malformedIdsAreBadRequestsAndNeverReachTheService(String id) throws Exception {
        mvc.perform(get("/api/medications/{id}", id))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_MEDICATION_ID"))
                .andExpect(jsonPath("$.parameter").value("id"))
                .andExpect(jsonPath("$.reason").value("invalid"));
        verify(service, never()).find(anyLong());
    }

    @Test
    void sqlInjectionStyleIdIsRejectedAsMalformed() throws Exception {
        mvc.perform(get("/api/medications/{id}", "1 OR 1=1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_MEDICATION_ID"));
        verify(service, never()).find(anyLong());
    }

    @Test
    void onlyGetIsSupported() throws Exception {
        mvc.perform(post("/api/medications/21")).andExpect(status().isMethodNotAllowed());
        mvc.perform(put("/api/medications/21")).andExpect(status().isMethodNotAllowed());
        mvc.perform(delete("/api/medications/21")).andExpect(status().isMethodNotAllowed());
        verify(service, never()).find(anyLong());
    }

    @Test
    void corsAllowsTheExpoWebOriginAndRejectsOthers() throws Exception {
        when(service.find(21L)).thenReturn(Optional.of(combination()));

        mvc.perform(options("/api/medications/21").header(HttpHeaders.ORIGIN, WEB_ORIGIN)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, WEB_ORIGIN));
        mvc.perform(get("/api/medications/21").header(HttpHeaders.ORIGIN, WEB_ORIGIN))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, WEB_ORIGIN));
        mvc.perform(get("/api/medications/21").header(HttpHeaders.ORIGIN, "http://evil.example.com"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }
}
