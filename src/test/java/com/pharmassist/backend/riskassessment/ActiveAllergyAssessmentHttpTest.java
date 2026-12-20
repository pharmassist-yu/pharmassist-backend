package com.pharmassist.backend.riskassessment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.pharmassist.backend.auth.AuthSecurityTestSupport;
import com.pharmassist.backend.auth.TcknRegistrationStatus;
import com.pharmassist.backend.profile.ProfileAllergyReader;
import com.pharmassist.backend.profile.ProfileAllergyReader.ActiveAllergies;
import com.pharmassist.backend.profile.ProfileAllergyReader.ListStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Source;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.AllergyReference;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.Component;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.Product;

/**
 * SCRUM-134 over HTTP with the production security chain, profile access filter and body limit. Catalog and
 * profile are test doubles; every id and name is synthetic.
 */
@WebMvcTest(ActiveAllergyAssessmentController.class)
@Import({ AuthSecurityTestSupport.class, ActiveAllergyAssessmentService.class })
class ActiveAllergyAssessmentHttpTest {

	private static final String URI = "/api/v1" + AssessmentOpenApi.PATH;
	private static final String CONFIRMED = "{\"medicationId\":\"12\",\"confirmed\":true}";
	private static final Source KUB = new Source("31", "KÜB", "Sentetik KÜB", "https://example.invalid/kub", "2");
	private static final Map<String, Object> SPEC = AssessmentOpenApi.spec();

	@Autowired MockMvc mvc;
	@Autowired ApplicationContext context;
	@Autowired TcknRegistrationStatus registration;
	@MockitoBean AssessmentCatalogRepository catalog;
	@MockitoBean ProfileAllergyReader profile;
	private MockHttpSession patient;

	@BeforeEach
	void setup() {
		reset(registration);
		patient = AuthSecurityTestSupport.patient(context, 10);
		when(registration.isRegistered(10)).thenReturn(true);
	}

	private MockHttpServletRequestBuilder assess(String body) {
		return post(URI).session(patient).with(csrf().asHeader()).contentType("application/json").content(body);
	}

	private ResultActions documented(ResultActions result, int status) throws Exception {
		var response = result.andExpect(status().is(status))
				.andExpect(header().string("Cache-Control", containsString("no-store")))
				.andExpect(content().contentTypeCompatibleWith("application/json"))
				.andExpect(jsonPath("$.notice.code").value("INFORMATIONAL_USE_ONLY"))
				.andExpect(jsonPath("$.notice.approved").value(false))
				.andExpect(jsonPath("$.notice.version").value("draft-1")).andReturn().getResponse();
		AssessmentOpenApi.assertMatches(SPEC, AssessmentOpenApi.responseSchema(SPEC, status), response.getContentAsByteArray());
		return result;
	}

	// ---- Access: shared security answers, no data access ----

	@Test
	void sessionCsrfRoleAndTcknAreEnforcedBeforeAnyDataAccess() throws Exception {
		mvc.perform(post(URI).with(csrf().asHeader()).contentType("application/json").content(CONFIRMED))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
				.andExpect(jsonPath("$.notice").doesNotExist());
		mvc.perform(post(URI).session(patient).contentType("application/json").content(CONFIRMED))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"))
				.andExpect(jsonPath("$.notice").doesNotExist());
		mvc.perform(post(URI).session(patient).with(csrf().useInvalidToken())
				.contentType("application/json").content(CONFIRMED))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
		when(registration.isRegistered(10)).thenReturn(false);
		mvc.perform(assess(CONFIRMED)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("TCKN_REQUIRED"))
				.andExpect(jsonPath("$.notice").doesNotExist());
		verifyNoInteractions(catalog, profile);
	}

	/** Open decision #4: the shared gate's 503 is the shared Error body, without the notice. */
	@Test
	void registrationStoreOutageIsTheSharedFilter503WithoutTheNotice() throws Exception {
		when(registration.isRegistered(10)).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic"));
		mvc.perform(assess(CONFIRMED)).andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("AUTH_UNAVAILABLE"))
				.andExpect(header().string("Cache-Control", containsString("no-store")))
				.andExpect(jsonPath("$.notice").doesNotExist());
		verifyNoInteractions(catalog, profile);
	}

	@Test
	void nonPatientRolesAreForbidden() throws Exception {
		for (String role : List.of("HEALTHCARE_PERSONNEL", "ADMIN")) {
			var session = AuthSecurityTestSupport.session(context, 20, role);
			mvc.perform(post(URI).session(session).with(csrf().asHeader()).contentType("application/json").content(CONFIRMED))
					.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"))
					.andExpect(jsonPath("$.notice").doesNotExist());
		}
		verifyNoInteractions(catalog, profile);
	}

	@Test
	void otherMethodsAnswer405AfterAccessChecks() throws Exception {
		for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE)) {
			mvc.perform(request(method, URI).session(patient).with(csrf().asHeader()))
					.andExpect(status().isMethodNotAllowed()).andExpect(header().string("Allow", containsString("POST")));
		}
		for (HttpMethod method : List.of(HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE)) {
			mvc.perform(request(method, URI).session(patient)).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.code").value("CSRF_INVALID"));
		}
		verifyNoInteractions(catalog, profile);
	}

	// ---- Request validation ----

	@ParameterizedTest
	@ValueSource(strings = { "{\"medicationId\":12,\"confirmed\":true}", "{\"medicationId\":\"012\",\"confirmed\":true}",
			"{\"medicationId\":\"12\",\"confirmed\":\"true\"}", "{\"medicationId\":\"12\"}",
			"{\"medicationId\":\"12\",\"confirmed\":true,\"accountId\":\"11\"}", "{\"confirmed\":true}",
			"{\"medicationId\":\"12\",\"medicationId\":\"13\",\"confirmed\":true}", "{\"medicationId\":\"12\",\"confirmed\":true} {}",
			"[]", "null", "", "{", "\"12\"" })
	void invalidBodiesAre400WithTheNoticeAndNoDataAccess(String body) throws Exception {
		documented(mvc.perform(assess(body)), 400).andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
				.andExpect(jsonPath("$.message").value("İstek geçersiz."));
		verifyNoInteractions(catalog, profile);
	}

	@Test
	void invalidFieldIsNamed() throws Exception {
		documented(mvc.perform(assess("{\"medicationId\":12,\"confirmed\":true}")), 400)
				.andExpect(jsonPath("$.field").value("medicationId"));
		documented(mvc.perform(assess("{\"medicationId\":\"12\",\"confirmed\":1}")), 400)
				.andExpect(jsonPath("$.field").value("confirmed"));
		documented(mvc.perform(assess("{\"medicationId\":\"12\",\"confirmed\":true,\"accountId\":\"11\"}")), 400)
				.andExpect(jsonPath("$.field").isEmpty());
	}

	@Test
	void queryParametersOversizedBodiesAndWrongMediaTypeAreRejected() throws Exception {
		documented(mvc.perform(assess(CONFIRMED).param("accountId", "11")), 400);
		String padded = "{\"medicationId\":\"12\",\"confirmed\":true" + " ".repeat(1_100) + "}";
		documented(mvc.perform(assess(padded)), 400);
		mvc.perform(assess("{\"x\":\"" + "a".repeat(9_000) + "\"}")).andExpect(status().is(413))
				.andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"))
				.andExpect(header().string("Cache-Control", containsString("no-store")))
				.andExpect(jsonPath("$.notice").doesNotExist());
		documented(mvc.perform(assess(CONFIRMED).contentType("text/plain")), 415)
				.andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
		verifyNoInteractions(catalog, profile);
	}

	// ---- Evaluation order ----

	@Test
	void notConfirmedReadsNoCatalogNoProfileAndDecryptsNothing() throws Exception {
		documented(mvc.perform(assess("{\"medicationId\":\"12\",\"confirmed\":false}")), 200)
				.andExpect(jsonPath("$.assessmentStatus").value("NOT_ASSESSED"))
				.andExpect(jsonPath("$.reason").value("NOT_CONFIRMED"))
				.andExpect(jsonPath("$.medication").isEmpty()).andExpect(jsonPath("$.checkedScope").isEmpty())
				.andExpect(jsonPath("$.noMatch").isEmpty()).andExpect(jsonPath("$.warnings").isEmpty());
		verifyNoInteractions(catalog, profile);
	}

	@Test
	void unknownAndHiddenProductsGiveIdenticalBodiesWithoutReadingTheProfile() throws Exception {
		when(catalog.visibleProduct(anyLong())).thenReturn(Optional.empty());
		byte[] unknown = documented(mvc.perform(assess("{\"medicationId\":\"999999\",\"confirmed\":true}")), 200)
				.andExpect(jsonPath("$.reason").value("PRODUCT_NOT_AVAILABLE")).andReturn().getResponse()
				.getContentAsByteArray();
		byte[] hidden = documented(mvc.perform(assess(CONFIRMED)), 200).andReturn().getResponse().getContentAsByteArray();
		assertThat(hidden).isEqualTo(unknown);
		verifyNoInteractions(profile);
	}

	@Test
	void catalogFailureIs503WithTheNotice() throws Exception {
		when(catalog.visibleProduct(12)).thenThrow(new DataAccessResourceFailureException("synthetic outage"));
		documented(mvc.perform(assess(CONFIRMED)), 503).andExpect(jsonPath("$.reason").value("CATALOG_UNAVAILABLE"))
				.andExpect(content().string(org.hamcrest.Matchers.not(containsString("synthetic outage"))));
		verifyNoInteractions(profile);
	}

	@Test
	void profileFailureIs503WithTheNotice() throws Exception {
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(true, component(9, 90L))));
		when(profile.activeIngredientAllergies()).thenThrow(new ProfileAllergyReader.Unavailable());
		documented(mvc.perform(assess(CONFIRMED)), 503).andExpect(jsonPath("$.reason").value("PROFILE_UNAVAILABLE"))
				.andExpect(jsonPath("$.warnings").isEmpty());
	}

	@Test
	void unexpectedFailureIs500WithTheNotice() throws Exception {
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(true, component(9, 90L))));
		when(profile.activeIngredientAllergies()).thenReturn(new ActiveAllergies(ListStatus.PRESENT, Set.of(9L)));
		// An inconsistent catalog answer (reference keyed under another id) is a programming error.
		when(catalog.references(any())).thenReturn(Map.of(9L, new AllergyReference(10, null, null, false)));
		documented(mvc.perform(assess(CONFIRMED)), 500).andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
	}

	/** Approved logging: fixed text and the exception class name only. Every value below is synthetic. */
	@Test
	@ExtendWith(OutputCaptureExtension.class)
	void failuresLogOnlyTheExceptionClassName(CapturedOutput output) throws Exception {
		var session = AuthSecurityTestSupport.patient(context, 640064);
		when(registration.isRegistered(640064)).thenReturn(true);
		String body = "{\"medicationId\":\"777000777000\",\"confirmed\":true}";
		var secret = new DataAccessResourceFailureException("jdbc:mysql://secret-host password=x 640064 919191");
		when(catalog.visibleProduct(777000777000L)).thenThrow(secret);
		mvc.perform(post(URI).session(session).with(csrf().asHeader()).contentType("application/json").content(body))
				.andExpect(status().isServiceUnavailable());
		reset(catalog);
		when(catalog.visibleProduct(777000777000L)).thenReturn(Optional.of(product(true, component(919191, 919191L))));
		when(profile.activeIngredientAllergies()).thenReturn(new ActiveAllergies(ListStatus.PRESENT, Set.of(919191L)));
		when(catalog.references(any())).thenThrow(secret);
		mvc.perform(post(URI).session(session).with(csrf().asHeader()).contentType("application/json").content(body))
				.andExpect(status().isServiceUnavailable());
		reset(catalog);
		when(catalog.visibleProduct(777000777000L)).thenReturn(Optional.of(product(true, component(919191, 919191L))));
		// An inconsistent catalog answer (reference keyed under another id) is a programming error: 500.
		when(catalog.references(any())).thenReturn(Map.of(919191L, new AllergyReference(10, null, null, false)));
		mvc.perform(post(URI).session(session).with(csrf().asHeader()).contentType("application/json").content(body))
				.andExpect(status().isInternalServerError());
		assertThat(output.getAll())
				.contains("Risk assessment catalog unavailable (product): DataAccessResourceFailureException")
				.contains("Risk assessment catalog unavailable (references): DataAccessResourceFailureException")
				.containsPattern("Unexpected risk assessment failure: [\\w.$]+\\R")
				.doesNotContain("secret-host").doesNotContain("password").doesNotContain("640064")
				.doesNotContain("777000777000").doesNotContain("919191").doesNotContain("confirmed");
	}

	// ---- Results ----

	@Test
	void completeWarningCarriesRiskTypeSourceAndScope() throws Exception {
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(true, component(8, 80L), component(9, 90L))));
		when(profile.activeIngredientAllergies()).thenReturn(new ActiveAllergies(ListStatus.PRESENT, Set.of(9L)));
		when(catalog.references(Set.of(9L))).thenReturn(Map.of(9L, new AllergyReference(9, 90L, null, false)));
		documented(mvc.perform(assess(CONFIRMED)), 200).andExpect(jsonPath("$.assessmentStatus").value("COMPLETE"))
				.andExpect(jsonPath("$.reason").isEmpty())
				.andExpect(jsonPath("$.medication.id").value("12"))
				.andExpect(jsonPath("$.warnings.length()").value(1))
				.andExpect(jsonPath("$.warnings[0].riskType").value("ACTIVE_INGREDIENT_ALLERGY"))
				.andExpect(jsonPath("$.warnings[0].componentIngredientId").value("9"))
				.andExpect(jsonPath("$.warnings[0].source.documentType").value("KÜB"))
				.andExpect(jsonPath("$.warnings[0].source.sourceId").value("31"))
				.andExpect(jsonPath("$.warnings[0].sourceStatus").value("CURRENT_KUB"))
				.andExpect(jsonPath("$.warnings[0].message").value(containsString("güncel KÜB")))
				.andExpect(jsonPath("$.checkedScope.datasetVersionId").value("3"))
				.andExpect(jsonPath("$.checkedScope.notChecked[0]").value("EXCIPIENTS"))
				.andExpect(jsonPath("$.unavailableChecks").isEmpty()).andExpect(jsonPath("$.noMatch").isEmpty());
	}

	/** PR #19 review: the HTTP answer for a known allergy whose component has no current KÜB. */
	@Test
	void missingCurrentKubKeepsTheWarningAndSaysTheMatchIsNotSourceConfirmed() throws Exception {
		var unsourced = new Component(9, "sentetik-9", 90L, null, true, null);
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(true, component(8, 80L), unsourced)));
		when(profile.activeIngredientAllergies()).thenReturn(new ActiveAllergies(ListStatus.PRESENT, Set.of(9L)));
		when(catalog.references(Set.of(9L))).thenReturn(Map.of(9L, new AllergyReference(9, 90L, null, false)));
		documented(mvc.perform(assess(CONFIRMED)), 200).andExpect(jsonPath("$.assessmentStatus").value("INCOMPLETE"))
				.andExpect(jsonPath("$.warnings.length()").value(1))
				.andExpect(jsonPath("$.warnings[0].riskType").value("ACTIVE_INGREDIENT_ALLERGY"))
				.andExpect(jsonPath("$.warnings[0].componentIngredientId").value("9"))
				.andExpect(jsonPath("$.warnings[0].source").isEmpty())
				.andExpect(jsonPath("$.warnings[0].sourceStatus").value("CURRENT_KUB_NOT_FOUND"))
				.andExpect(jsonPath("$.warnings[0].message").value(containsString("kaynağı bulunamadı")))
				.andExpect(jsonPath("$.warnings[0].message").value(containsString("kaynakla doğrulanmadı")))
				.andExpect(jsonPath("$.unavailableChecks.length()").value(1))
				.andExpect(jsonPath("$.unavailableChecks[0].code").value("COMPONENT_SOURCE_MISSING"))
				.andExpect(jsonPath("$.unavailableChecks[0].ingredientIds[0]").value("9"))
				.andExpect(jsonPath("$.noMatch").isEmpty())
				.andExpect(jsonPath("$.notice.code").value("INFORMATIONAL_USE_ONLY"));
	}

	@Test
	void unresolvedPairDoesNotSuppressAKnownWarning() throws Exception {
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(true, component(8, null), component(9, 90L))));
		when(profile.activeIngredientAllergies()).thenReturn(new ActiveAllergies(ListStatus.PRESENT, Set.of(9L)));
		when(catalog.references(Set.of(9L))).thenReturn(Map.of(9L, new AllergyReference(9, 90L, null, false)));
		documented(mvc.perform(assess(CONFIRMED)), 200).andExpect(jsonPath("$.assessmentStatus").value("INCOMPLETE"))
				.andExpect(jsonPath("$.warnings[0].componentIngredientId").value("9"))
				.andExpect(jsonPath("$.unavailableChecks[0].code").value("MOIETY_MAPPING_MISSING"))
				.andExpect(jsonPath("$.unavailableChecks[0].pairs[0].allergyIngredientId").value("9"))
				.andExpect(jsonPath("$.unavailableChecks[0].pairs[0].componentIngredientId").value("8"))
				.andExpect(jsonPath("$.noMatch").isEmpty());
	}

	@Test
	void unverifiedProductStillWarnsAndIsIncomplete() throws Exception {
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(false, component(9, 90L))));
		when(profile.activeIngredientAllergies()).thenReturn(new ActiveAllergies(ListStatus.PRESENT, Set.of(9L)));
		when(catalog.references(Set.of(9L))).thenReturn(Map.of(9L, new AllergyReference(9, 90L, null, false)));
		documented(mvc.perform(assess(CONFIRMED)), 200).andExpect(jsonPath("$.assessmentStatus").value("INCOMPLETE"))
				.andExpect(jsonPath("$.medication.catalogStatus").value("UNVERIFIED"))
				.andExpect(jsonPath("$.unavailableChecks[0].code").value("PRODUCT_RECORD_NOT_VERIFIED"))
				.andExpect(jsonPath("$.warnings.length()").value(1));
	}

	@Test
	void noMatchIsScopedAndOnlyForComplete() throws Exception {
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(true, component(8, 80L))));
		when(profile.activeIngredientAllergies()).thenReturn(new ActiveAllergies(ListStatus.PRESENT, Set.of(9L)));
		when(catalog.references(Set.of(9L))).thenReturn(Map.of(9L, new AllergyReference(9, 90L, null, false)));
		documented(mvc.perform(assess(CONFIRMED)), 200).andExpect(jsonPath("$.assessmentStatus").value("COMPLETE"))
				.andExpect(jsonPath("$.noMatch.basis").value("NO_MATCHING_INGREDIENT"))
				.andExpect(jsonPath("$.noMatch.message").value(containsString("kontrol edilen etken")))
				.andExpect(jsonPath("$.checkedScope.checkedAllergyIngredientIds[0]").value("9"));
	}

	@Test
	void theResponseNeverEchoesTheRequestBodyOrAnAccountId() throws Exception {
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(true, component(8, 80L))));
		when(profile.activeIngredientAllergies()).thenReturn(new ActiveAllergies(ListStatus.NONE_REPORTED, Set.of()));
		when(catalog.references(Set.of())).thenReturn(Map.of());
		var body = documented(mvc.perform(assess(CONFIRMED)), 200).andExpect(jsonPath("$.noMatch.basis").value("NONE_REPORTED"))
				.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(body).doesNotContain("accountId", "\"10\"");
	}

	private static Product product(boolean verified, Component... components) {
		return new Product(12, "Sentetik Ürün", 3, verified, List.of(components));
	}

	private static Component component(long id, Long moiety) {
		return new Component(id, "sentetik-" + id, moiety, null, true, KUB);
	}
}
