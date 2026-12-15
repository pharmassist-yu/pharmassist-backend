package com.pharmassist.backend.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;
import com.pharmassist.backend.auth.AuthSecurityTestSupport;
import com.pharmassist.backend.config.CorsConfig;
import com.pharmassist.backend.search.MedicationSearchResponse.Item;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * P-37a (SCRUM-121): HTTP-level contract of GET /api/medications/search with the service mocked.
 * Covers status codes, JSON/UTF-8 wire format, the error body shape, unsupported methods and CORS.
 * It needs no database, so it runs under the default Surefire includes.
 */
@WebMvcTest(MedicationSearchController.class)
@Import({ CorsConfig.class, AuthSecurityTestSupport.class })
class MedicationSearchHttpContractTest {
    private static final String SEARCH = "/api/medications/search";
    private static final String WEB_ORIGIN = "http://localhost:8081";

    @Autowired MockMvc mvc;
    @MockitoBean MedicationSearchService service;

    @Test
    void successfulSearchReturnsJsonWithTheDocumentedEnvelope() throws Exception {
        when(service.search(any())).thenReturn(new MedicationSearchResponse(
                List.of(new Item("12", "Parol 500 mg Tablet", List.of("Parasetamol"), "500 mg", "Tablet")),
                1, "parol", "name", "relevance"));

        mvc.perform(get(SEARCH).param("query", "parol"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, org.hamcrest.Matchers.startsWith("application/json")))
                .andExpect(jsonPath("$.totalCount").value(1))
                .andExpect(jsonPath("$.query").value("parol"))
                .andExpect(jsonPath("$.filter").value("name"))
                .andExpect(jsonPath("$.sortBy").value("relevance"))
                .andExpect(jsonPath("$.items[0].id").value("12"))
                .andExpect(jsonPath("$.items[0].activeIngredients[0]").value("Parasetamol"))
                .andExpect(jsonPath("$.items[0].strength").value("500 mg"))
                .andExpect(jsonPath("$.items[0].pharmaceuticalForm").value("Tablet"));
    }

    @Test
    void noMatchIsAnOkResponseWithAnEmptyList() throws Exception {
        when(service.search(any())).thenReturn(new MedicationSearchResponse(List.of(), 0, "zzzz", "name", "relevance"));

        mvc.perform(get(SEARCH).param("query", "zzzz"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.totalCount").value(0));
    }

    @Test
    void utf8QueryReachesTheServiceAndUtf8ResponseIsNotGarbled() throws Exception {
        when(service.search(any())).thenReturn(new MedicationSearchResponse(
                List.of(new Item("7", "Ağrı Kesici İbuprofen", List.of("İbuprofen"), null, "Şurup")),
                1, "İbuprofen", "activeIngredient", "nameAsc"));

        // The URI template percent-encodes "İbuprofen" as UTF-8, like a browser or the Expo client does.
        var result = mvc.perform(get(SEARCH + "?query={q}&filter=activeIngredient&sortBy=nameAsc", "İbuprofen"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].name").value("Ağrı Kesici İbuprofen"))
                .andExpect(jsonPath("$.items[0].pharmaceuticalForm").value("Şurup"))
                .andReturn();

        ArgumentCaptor<MedicationSearchRequest> captured = ArgumentCaptor.forClass(MedicationSearchRequest.class);
        verify(service).search(captured.capture());
        assertThat(captured.getValue().query()).isEqualTo("İbuprofen");
        assertThat(captured.getValue().filter()).isEqualTo(MedicationSearchRequest.Filter.ACTIVE_INGREDIENT);
        assertThat(captured.getValue().sortBy()).isEqualTo(MedicationSearchRequest.Sort.NAME_ASC);
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("İbuprofen", "Şurup");
        // The bytes themselves must be valid UTF-8 (strength is absent, not null).
        assertThat(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8)).doesNotContain("�");
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("\"strength\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "a", "12345", "ab;DROP", "ab<script>", "ab'--", "ab\"cd", "ab\\cd"})
    void invalidQueriesAreRejectedWithoutCallingTheService(String query) throws Exception {
        mvc.perform(get(SEARCH).param("query", query))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.parameter").value("query"));
        verify(service, never()).search(any());
    }

    @Test
    void queryOverOneHundredCharactersIsRejected() throws Exception {
        mvc.perform(get(SEARCH).param("query", "a".repeat(101)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("too-long"));
        verify(service, never()).search(any());
    }

    @Test
    void missingQueryIsBadRequestNotServerError() throws Exception {
        mvc.perform(get(SEARCH))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.reason").value("empty"));
        verify(service, never()).search(any());
    }

    @Test
    void errorBodiesHaveExactlyTheDocumentedKeysAndATurkishMessage() throws Exception {
        mvc.perform(get(SEARCH).param("query", "a"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, org.hamcrest.Matchers.startsWith("application/json")))
                .andExpect(jsonPath("$.code").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.message").value("Arama metni en az iki harf içermelidir."))
                .andExpect(jsonPath("$.parameter").value("query"))
                .andExpect(jsonPath("$.reason").value("too-short"))
                .andExpect(jsonPath("$.length()").value(4));
    }

    @Test
    void unsupportedOrRepeatedParametersAreBadRequests() throws Exception {
        mvc.perform(get(SEARCH).param("query", "parol").param("limit", "5"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mvc.perform(get(SEARCH).param("query", "parol").param("query", "aspirin"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mvc.perform(get(SEARCH).param("query", "parol").param("filter", "Name"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FILTER"));
        mvc.perform(get(SEARCH).param("query", "parol").param("sortBy", "price"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_SORT_BY"));
        verify(service, never()).search(any());
    }

    @Test
    void onlyGetIsSupported() throws Exception {
        mvc.perform(post(SEARCH).param("query", "parol")).andExpect(status().isMethodNotAllowed());
        mvc.perform(delete(SEARCH).param("query", "parol")).andExpect(status().isMethodNotAllowed());
        verify(service, never()).search(any());
    }

    @Test
    void corsAllowsTheExpoWebOriginAndRejectsOthers() throws Exception {
        when(service.search(any())).thenReturn(new MedicationSearchResponse(List.of(), 0, "parol", "name", "relevance"));

        mvc.perform(options(SEARCH).header(HttpHeaders.ORIGIN, WEB_ORIGIN)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, WEB_ORIGIN));
        mvc.perform(get(SEARCH).param("query", "parol").header(HttpHeaders.ORIGIN, WEB_ORIGIN))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, WEB_ORIGIN));
        mvc.perform(get(SEARCH).param("query", "parol").header(HttpHeaders.ORIGIN, "http://evil.example.com"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @Test
    void acceptHeaderForNonJsonIsNotAcceptable() throws Exception {
        mvc.perform(get(SEARCH).param("query", "parol").accept(MediaType.TEXT_HTML))
                .andExpect(status().isNotAcceptable());
    }
}
