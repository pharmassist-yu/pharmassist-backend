package com.pharmassist.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import com.pharmassist.backend.auth.AuthSecurityTestSupport;
import com.pharmassist.backend.auth.TcknRegistrationStatus;
import com.pharmassist.backend.medication.ConditionCatalog;
import com.pharmassist.backend.medication.ExcipientCatalog;
import com.pharmassist.backend.medication.ProfileMedicationCatalog;
import com.pharmassist.backend.profile.ProfileRecords.*;
import com.pharmassist.backend.profile.MedicationInput.*;

/** Production HTTP/session gates, services, repository and crypto. JDBC and catalog are test doubles. */
@WebMvcTest(ProfileController.class)
@Import({AuthSecurityTestSupport.class, ProfileConfiguration.class, ProfileReadService.class,
		ProfileDemographicsService.class, ProfileListService.class, ProfileMedicationService.class,
		ProfileRepository.class, ProfileEncryptionService.class, ProfileEncryptionServiceTest.TestKeys.class})
class ProfileControllerHttpTest {
	private static final String BASE = "/api/v1/profile";
	private static final String MEDS = BASE + "/medications";
	private static final String DOSE = """
			{"doseValue":0.125,"doseUnitId":7,"frequencyType":"REGULAR","doseCount":1,
			 "intervalValue":2,"intervalUnit":"DAY"}
			""";
	private static final String ADD = "{\"medicationId\":42," + DOSE.substring(1);
	private final UUID entry = UUID.randomUUID();
	@Autowired MockMvc mvc;
	@Autowired ApplicationContext context;
	@Autowired ProfileEncryptionService crypto;
	@MockitoBean JdbcTemplate jdbc;
	@MockitoBean PlatformTransactionManager transactions;
	@MockitoBean ProfileCatalogResolver catalogs;
	@MockitoBean ProfileMedicationCatalog products;
	@Autowired TcknRegistrationStatus registration;
	private MockHttpSession patient;

	@BeforeEach
	void setup() {
		reset(registration);
		patient = AuthSecurityTestSupport.patient(context, 10);
		when(registration.isRegistered(10)).thenReturn(true);
		when(transactions.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
		when(jdbc.update(anyString(), any(PreparedStatementSetter.class))).thenReturn(1);
		when(products.product(42)).thenReturn(java.util.Optional.of(new ProfileMedicationCatalog.Product(42, 4, "Synthetic")));
		when(products.unit(7)).thenReturn(java.util.Optional.of(new ProfileMedicationCatalog.Unit(7, "mg")));
	}

	private MockHttpServletRequestBuilder write(MockHttpServletRequestBuilder builder, long version, String body) {
		return builder.session(patient).with(csrf().asHeader()).contentType("application/json").content(body)
				.header("If-Match", "\"" + version + "\"");
	}

	@Test
	void sectionVersionCannotValidateCachedDataFromAnotherSession() throws Exception {
		var other = AuthSecurityTestSupport.patient(context, 11);
		when(registration.isRegistered(11)).thenReturn(true);
		var tag = mvc.perform(get(MEDS).session(other)).andExpect(status().isOk())
				.andExpect(header().string("ETag", "\"0\"")).andReturn().getResponse().getHeader("ETag");
		mvc.perform(get(MEDS).session(patient).header("If-None-Match", tag))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
				.andExpect(header().string("Cache-Control", containsString("no-store")));
	}

	@Test
	void readMatrixRejectsBytesAndValidatorsBeforeStorage() throws Exception {
		for (String path : List.of(BASE, MEDS, BASE + "/conditions", BASE + "/demographics",
				BASE + "/allergies/active", BASE + "/allergies/excipient", BASE + "/catalog/dose-units",
				BASE + "/catalog/active-ingredients", BASE + "/catalog/excipients", BASE + "/catalog/conditions")) {
			for (var method : List.of(HttpMethod.GET, HttpMethod.HEAD)) {
				mvc.perform(request(method, path)).andExpect(status().isUnauthorized());
				when(registration.isRegistered(10)).thenReturn(false);
				mvc.perform(request(method, path).session(patient)).andExpect(status().isForbidden());
				when(registration.isRegistered(10)).thenReturn(true);
				for (String body : List.of(" \t", "{\"accountId\":11}", "{")) {
					var result = mvc.perform(request(method, path).session(patient).contentType("application/json").content(body))
							.andExpect(handler().handlerType(ProfileController.class))
							.andExpect(status().isBadRequest()).andExpect(header().doesNotExist("ETag"))
							.andExpect(header().string("Cache-Control", containsString("no-store"))).andReturn();
					assertThat(result.getRequest().getContentAsByteArray()).isEqualTo(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
				}
				for (String tag : List.of("*", "bad", "W/\"0\"", "\"0\"")) {
					mvc.perform(request(method, path).session(patient).header("If-None-Match", tag))
							.andExpect(status().isBadRequest()).andExpect(header().doesNotExist("ETag"));
				}
			}
		}
		verifyNoInteractions(jdbc, products, catalogs);
	}

	@Test
	void unsupportedPatchReachesMvcOnlyForDocumentedProfilePaths() throws Exception {
		var paths = (Map<?, ?>) ProfileOpenApiContractTest.spec().get("paths");
		assertThat(paths).hasSize(19);
		for (var path : paths.keySet()) {
			// SCRUM-134's controller is not in this slice; ActiveAllergyAssessmentHttpTest covers its 405s.
			if (path.toString().startsWith("/profile/risk-assessment/")) continue;
			String uri = "/api/v1" + path.toString().replace("{entryId}", entry.toString());
			mvc.perform(patch(uri).session(patient).with(csrf()))
					.andExpect(status().isMethodNotAllowed())
					.andExpect(header().exists("Allow"));
		}
		for (String uri : List.of(BASE + "/tckn", BASE + "/unknown", MEDS + "/" + entry + "/extra")) {
			mvc.perform(patch(uri).session(patient).with(csrf())).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		}
		verifyNoInteractions(jdbc);
	}

	@Test
	void unsupportedPatchStillRequiresSessionCsrfAndRegistration() throws Exception {
		String uri = MEDS + "/" + entry;
		mvc.perform(patch(uri).with(csrf())).andExpect(status().isUnauthorized());
		mvc.perform(patch(uri).session(patient)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("CSRF_INVALID"));
		mvc.perform(patch(uri).session(patient).with(csrf().useInvalidToken())).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("CSRF_INVALID"));
		verifyNoInteractions(registration);
		when(registration.isRegistered(10)).thenReturn(false);
		mvc.perform(patch(uri).session(patient).with(csrf())).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("TCKN_REQUIRED"));
		verifyNoInteractions(jdbc);
	}

	@Test
	void matchingVersionsDoNotGrantAccessToAnotherEntry() throws Exception {
		seedMedication();
		var other = AuthSecurityTestSupport.patient(context, 11);
		when(registration.isRegistered(11)).thenReturn(true);
		var id = UUID.randomUUID();
		var item = new Medication(42, 4, new Dosage(BigDecimal.ONE, 7, FrequencyType.AS_NEEDED, null, null, null),
				"Historical", "mg");
		row(11, "patient_profile_list_state", new UUID(0, 0), "LIST/MEDICATION", 5,
				new Manifest(Status.PRESENT, Map.of(id, 3L)));
		row(11, "patient_profile_entry", id, "ENTRY/MEDICATION", 3, item);
		mvc.perform(get(MEDS).session(patient)).andExpect(status().isOk()).andExpect(header().string("ETag", "\"5\""))
				.andExpect(content().string(containsString(entry.toString())));
		mvc.perform(get(MEDS).session(other)).andExpect(status().isOk()).andExpect(header().string("ETag", "\"5\""))
				.andExpect(content().string(containsString(id.toString())))
				.andExpect(content().string(not(containsString(entry.toString()))));
		mvc.perform(head(MEDS).session(other).header("If-None-Match", "\"5\"")).andExpect(status().isBadRequest());
		String foreign = MEDS + "/" + entry;
		mvc.perform(write(put(foreign), 5, DOSE).session(other).header("X-Entry-Version", "3"))
				.andExpect(status().isPreconditionFailed());
		mvc.perform(write(delete(foreign), 5, "").session(other).header("X-Entry-Version", "3"))
				.andExpect(status().isPreconditionFailed());
		mvc.perform(write(patch(foreign), 5, DOSE).session(other).header("X-Entry-Version", "3"))
				.andExpect(status().isMethodNotAllowed());
		verify(jdbc, never()).update(anyString(), any(PreparedStatementSetter.class));
	}

	@Test
	void readsRefuseUndocumentedBodiesBeforeLoadingRecords() throws Exception {
		mvc.perform(get(BASE).session(patient).contentType("application/json").content("{\"accountId\":11}"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		verifyNoInteractions(jdbc);
	}

	@Test
	void int64SelectionAndResponsePreserveEveryDigitBeyondJavascriptSafeRange() throws Exception {
		long id = 9_007_199_254_740_993L;
		when(catalogs.resolve(Kind.ACTIVE, id)).thenReturn(new ActiveAllergy(id));
		String selection = "{\"type\":\"ACTIVE\",\"activeIngredientId\":" + id + "}";
		var response = mvc.perform(write(post(BASE + "/allergies/active"), 0, selection))
				.andExpect(status().isCreated()).andReturn().getResponse();
		var item = new tools.jackson.databind.json.JsonMapper().readTree(response.getContentAsByteArray())
				.at("/items/0/activeIngredientId");
		assertThat(item.isIntegralNumber()).isTrue();
		assertThat(item.toString()).isEqualTo(Long.toString(id));
	}

	@Test
	void combinedReadNeverClaimsEmptyListsWereReported() throws Exception {
		var body = ProfileOpenApiContractTest.at(ProfileOpenApiContractTest.spec(), "components", "responses",
				"HealthProfile", "content", "application/json", "example");
		String example = new tools.jackson.databind.json.JsonMapper().writeValueAsString(body);
		mvc.perform(get(BASE).session(patient)).andExpect(status().isOk())
				.andExpect(content().json(example, org.springframework.test.json.JsonCompareMode.STRICT))
				.andExpect(header().doesNotExist("ETag"))
				.andExpect(header().string("Cache-Control", containsString("no-store")))
				.andExpect(jsonPath("$.demographics.age").isEmpty())
				.andExpect(jsonPath("$.conditions.status").value("NOT_RECORDED"))
				.andExpect(jsonPath("$.allergies.active.status").value("NOT_RECORDED"))
				.andExpect(jsonPath("$.allergies.excipient.items").isEmpty())
				.andExpect(jsonPath("$.medications.status").value("NOT_RECORDED"))
				.andExpect(jsonPath("$.accountId").doesNotExist());
	}

	@Test
	void createsMedicationWithServerResolvedSnapshotOnly() throws Exception {
		mvc.perform(write(post(MEDS), 0, ADD)).andExpect(status().isCreated()).andExpect(header().string("ETag", "\"1\""))
				.andExpect(jsonPath("$.status").value("PRESENT")).andExpect(jsonPath("$.items[0].entryId").exists())
				.andExpect(jsonPath("$.items[0].productName").value("Synthetic"))
				.andExpect(jsonPath("$.items[0].datasetVersionId").value(4))
				.andExpect(jsonPath("$.items[0].doseUnitCode").value("mg"))
				.andExpect(jsonPath("$.items[0].doseValue").value(0.125))
				.andExpect(jsonPath("$.items[0].intervalUnit").value("DAY"))
				.andExpect(jsonPath("$.items[0].sealedPayload").doesNotExist());
	}

	@Test
	void existingRegimenIsEditedInPlaceAndLastDeleteResetsStatus() throws Exception {
		seedMedication();
		mvc.perform(get(MEDS).session(patient)).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].version").value(3));
		mvc.perform(write(put(MEDS + "/" + entry), 5, DOSE).header("X-Entry-Version", "3"))
				.andExpect(status().isOk()).andExpect(header().string("ETag", "\"6\""))
				.andExpect(jsonPath("$.items[0].version").value(4)).andExpect(jsonPath("$.items[0].doseValue").value(0.125))
				.andExpect(jsonPath("$.items[0].productName").value("Historical"));
		verify(products, never()).product(anyLong());
		// Each request sees the same immutable JDBC fixture.
		mvc.perform(write(delete(MEDS + "/" + entry), 5, "").header("X-Entry-Version", "3"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
				.andExpect(jsonPath("$.status").value("NOT_RECORDED"));
	}

	@Test
	void changedMeaningOfUnitIdCannotRewriteHistoricalDose() throws Exception {
		seedMedication();
		when(products.unit(7)).thenReturn(java.util.Optional.of(new ProfileMedicationCatalog.Unit(7, "g")));
		mvc.perform(write(put(MEDS + "/" + entry), 5, DOSE).header("X-Entry-Version", "3"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.field").value("doseUnitId"));
		mvc.perform(get(MEDS).session(patient)).andExpect(jsonPath("$.items[0].doseUnitCode").value("mg"))
				.andExpect(jsonPath("$.version").value(5));
		verify(jdbc, never()).update(anyString(), any(PreparedStatementSetter.class));
	}

	@Test
	void registrationRevokedBetweenFilterAndStoragePreventsWrites() throws Exception {
		when(registration.isRegistered(10)).thenReturn(true, false);
		mvc.perform(write(post(MEDS), 0, ADD)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("TCKN_REQUIRED"));
		verifyNoInteractions(jdbc, products);
	}

	@Test
	void acceptsAnotherRegimenForTheSameProduct() throws Exception {
		seedMedication();
		mvc.perform(write(post(MEDS), 5, ADD)).andExpect(status().isCreated())
				.andExpect(jsonPath("$.items.length()").value(2));
	}

	@Test
	void rejectsConflictingDeclarationAndStaleVersionsWithoutWriting() throws Exception {
		seedMedication();
		mvc.perform(write(put(MEDS + "/status"), 5, "{\"status\":\"NONE_REPORTED\"}")).andExpect(status().isConflict());
		mvc.perform(write(put(MEDS + "/" + entry), 4, DOSE).header("X-Entry-Version", "3"))
				.andExpect(status().isPreconditionFailed());
		mvc.perform(write(delete(MEDS + "/" + entry), 5, "").header("X-Entry-Version", "2"))
				.andExpect(status().isPreconditionFailed());
		verify(jdbc, never()).update(anyString(), any(PreparedStatementSetter.class));
	}

	@Test
	void patientCannotSelectOrChangeAnotherOwnersEntry() throws Exception {
		seedMedication();
		var other = AuthSecurityTestSupport.patient(context, 11);
		when(registration.isRegistered(11)).thenReturn(true);
		mvc.perform(get(MEDS).session(other)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
		mvc.perform(get(MEDS + "?accountId=10").session(other)).andExpect(status().isBadRequest());
		mvc.perform(write(delete(MEDS + "/" + entry), 0, "").session(other).header("X-Entry-Version", "3"))
				.andExpect(status().isPreconditionFailed());
		mvc.perform(write(put(MEDS + "/" + entry), 0, DOSE).session(other).header("X-Entry-Version", "3"))
				.andExpect(status().isPreconditionFailed());
		mvc.perform(write(post(MEDS), 0, "{\"accountId\":10," + ADD.substring(1)).session(other))
				.andExpect(status().isBadRequest());
		verify(jdbc, never()).update(anyString(), any(PreparedStatementSetter.class));
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "/conditions", "/demographics", "/allergies/active", "/allergies/excipient",
			"/medications", "/catalog/dose-units", "/catalog/active-ingredients",
			"/catalog/excipients", "/catalog/conditions"})
	void allReadPathsFailClosedWithoutTckn(String path) throws Exception {
		when(registration.isRegistered(10)).thenReturn(false);
		mvc.perform(get(BASE + path).session(patient)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("TCKN_REQUIRED"));
		verifyNoInteractions(jdbc, products);
	}

	@Test
	void writeRequiresSessionCsrfAndRegistration() throws Exception {
		mvc.perform(get(MEDS)).andExpect(status().isUnauthorized());
		mvc.perform(post(MEDS).session(patient).content(ADD)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("CSRF_INVALID"));
		when(registration.isRegistered(10)).thenReturn(false);
		mvc.perform(write(post(MEDS), 0, ADD)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("TCKN_REQUIRED"));
		verifyNoInteractions(jdbc, products);
	}

	@Test
	void unknownProductAndUnitAndBadFrequencyAreFieldErrors() throws Exception {
		mvc.perform(write(post(MEDS), 0, ADD.replace(":42", ":43"))).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.field").value("medicationId"));
		mvc.perform(write(post(MEDS), 0, ADD.replace(":7", ":8"))).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.field").value("doseUnitId"));
		mvc.perform(write(post(MEDS), 0, ADD.replace(":2,", ":0,"))).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("FREQUENCY_INVALID"));
		mvc.perform(write(post(MEDS), 0, ADD.replace("0.125", "0.1234"))).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("DOSE_PRECISION_EXCEEDED"));
		verify(jdbc, never()).update(anyString(), any(PreparedStatementSetter.class));
	}

	@Test
	void unitCatalogAndTechnicalBoundaries() throws Exception {
		mvc.perform(write(post(MEDS), 0, ADD.replace("0.125", "100e2147483647")))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("DOSE_OUT_OF_RANGE"))
				.andExpect(jsonPath("$.field").value("doseValue"));
		verifyNoInteractions(jdbc);
		when(products.units()).thenReturn(List.of(new ProfileMedicationCatalog.Unit(7, "mg")));
		mvc.perform(get(BASE + "/catalog/dose-units").session(patient)).andExpect(status().isOk())
				.andExpect(jsonPath("$[0].doseUnitId").value(7)).andExpect(jsonPath("$[0].code").value("mg"));
		mvc.perform(write(post(MEDS), 0, ADD.replace("0.125", "9999999.999"))).andExpect(status().isCreated());
		mvc.perform(write(post(MEDS), 0, ADD.replace("0.125", "10000000"))).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("DOSE_OUT_OF_RANGE"));
		mvc.perform(write(post(MEDS), 0, ADD.replace(":2,", ":2147483648,"))).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("FREQUENCY_INVALID"));
		mvc.perform(write(post(MEDS), 0, ADD.replace("REGULAR", "UNSUPPORTED"))).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.field").value("frequencyType"));
	}

	@Test
	void asNeededMayOmitValuesButNotKeysAndWritesRequireExactPreconditions() throws Exception {
		String asNeeded = ADD.replace("REGULAR", "AS_NEEDED").replace(":1,", ":null,")
				.replace(":2,", ":null,").replace("\"DAY\"", "null");
		mvc.perform(write(post(MEDS), 0, asNeeded)).andExpect(status().isCreated())
				.andExpect(jsonPath("$.items[0].doseCount").isEmpty());
		mvc.perform(write(post(MEDS), 0, asNeeded.replace("\"doseCount\":null,", "")))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.field").value("doseCount"));
		mvc.perform(write(put(MEDS + "/" + entry), 2, DOSE)).andExpect(status().is(428));
		mvc.perform(write(post(MEDS), 0, ADD).header("If-Match", "*")).andExpect(status().isBadRequest());
		mvc.perform(write(put(MEDS + "/status"), 0, "{\"status\":\"PRESENT\"}")).andExpect(status().isBadRequest());
	}

	@Test
	@ExtendWith(OutputCaptureExtension.class)
	void strictJsonAndVersionErrorsNeverEchoHealthInputs(CapturedOutput output) throws Exception {
		mvc.perform(post(MEDS).session(patient).with(csrf().asHeader()).content(ADD)).andExpect(status().is(428));
		for (String bad : List.of(ADD + "{}", "{\"medicationId\":4," + ADD.substring(1), "{\"secret\":\"marker\"}", "{")) {
			mvc.perform(write(post(MEDS), 0, bad)).andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
					.andExpect(content().string(not(containsString("marker"))));
		}
		mvc.perform(write(post(MEDS), 0, ADD).contentType("text/plain")).andExpect(status().isUnsupportedMediaType());
		when(products.product(42)).thenThrow(new IllegalStateException("private-marker"));
		mvc.perform(write(post(MEDS), 0, ADD)).andExpect(status().isServiceUnavailable())
				.andExpect(content().string(not(containsString("private-marker"))));
		assertThat(output.getAll()).doesNotContain("private-marker");
	}

	@Test
	void configuredSexCodesAreAcceptedExactlyAndOthersNeverReachStorage() throws Exception {
		String body = "{\"birthDate\":null,\"sex\":%s,\"pregnant\":null,\"breastfeeding\":null}";
		for (String rejected : List.of("\"female\"", "\"OTHER\"", "\"\"", "\" MALE\"", "1", "true")) {
			mvc.perform(write(put(BASE + "/demographics"), 0, body.formatted(rejected)))
					.andExpect(status().isBadRequest()).andExpect(jsonPath("$.field").value("sex"));
		}
		verify(jdbc, never()).update(anyString(), any(PreparedStatementSetter.class));
		for (String accepted : List.of("FEMALE", "MALE")) {
			mvc.perform(write(put(BASE + "/demographics"), 0, body.formatted("\"" + accepted + "\"")))
					.andExpect(status().isOk()).andExpect(jsonPath("$.sex").value(accepted));
		}
	}

	@Test
	void conditionSearchTakesExactlyOneQueryAndReturnsWhoCodingWithAttribution() throws Exception {
		String search = BASE + "/catalog/conditions";
		when(catalogs.conditions("baş ağrısı")).thenReturn(List.of(new ConditionCatalog.Option(9007199254740993L, "ZZ05", "Beş")));
		mvc.perform(get(search).param("q", "baş ağrısı").session(patient)).andExpect(status().isOk())
				.andExpect(header().doesNotExist("ETag")).andExpect(header().string("Cache-Control", containsString("no-store")))
				.andExpect(jsonPath("$.release").value("2026-01")).andExpect(jsonPath("$.language").value("tr"))
				.andExpect(jsonPath("$.attribution").value(containsString("World Health Organization")))
				.andExpect(content().string(containsString("\"conditionId\":9007199254740993")))
				.andExpect(jsonPath("$.items[0].uri").value("http://id.who.int/icd/release/11/2026-01/mms/9007199254740993"));
		for (var invalid : List.of(get(search), get(search).param("q", "a", "b"), get(search).param("q", "ab").param("x", "1"),
				get(BASE + "/catalog/excipients").param("q", "ab").param("x", "1"),
				get(BASE + "/catalog/excipients").param("q", "a", "b"), get(BASE + "/catalog/excipients").param("x", "1"),
				get(BASE).param("q", "ab"))) {
			mvc.perform(invalid.session(patient)).andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		}
		when(catalogs.conditions("a")).thenThrow(new ProfileInputException(ProfileError.INVALID_REQUEST, "q"));
		mvc.perform(get(search).param("q", "a").session(patient)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.field").value("q"));
		when(catalogs.conditions("xx")).thenThrow(new ProfileStorageException(ProfileStorageException.Reason.CATALOG_UNAVAILABLE));
		mvc.perform(get(search).param("q", "xx").session(patient)).andExpect(status().isServiceUnavailable());
		verify(catalogs, never()).excipients();
	}

	@Test
	void excipientOptionsComeFromTheDictionary() throws Exception {
		when(catalogs.excipients()).thenReturn(List.of(new ExcipientCatalog.Option(3, "Sentetik")));
		mvc.perform(get(BASE + "/catalog/excipients").session(patient)).andExpect(status().isOk())
				.andExpect(jsonPath("$[0].excipientId").value(3)).andExpect(jsonPath("$[0].name").value("Sentetik"));
		when(catalogs.excipients()).thenThrow(new ProfileStorageException(ProfileStorageException.Reason.CATALOG_UNAVAILABLE));
		mvc.perform(get(BASE + "/catalog/excipients").session(patient)).andExpect(status().isServiceUnavailable());
		when(catalogs.excipients("lak")).thenReturn(List.of(new ExcipientCatalog.Option(4, "Laktoz")));
		mvc.perform(get(BASE + "/catalog/excipients").param("q", "lak").session(patient)).andExpect(status().isOk())
				.andExpect(jsonPath("$[0].excipientId").value(4));
		when(catalogs.excipients("a")).thenThrow(new ProfileInputException(ProfileError.INVALID_REQUEST, "q"));
		mvc.perform(get(BASE + "/catalog/excipients").param("q", "a").session(patient)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.field").value("q"));
	}

	@Test
	void activeIngredientOptionsComeFromTheCatalog() throws Exception {
		when(catalogs.activeIngredients()).thenReturn(List.of(
				new com.pharmassist.backend.medication.ActiveIngredientCatalog.Ingredient(9007199254740993L, "Parasetamol")));
		mvc.perform(get(BASE + "/catalog/active-ingredients").session(patient)).andExpect(status().isOk())
				.andExpect(header().doesNotExist("ETag")).andExpect(header().string("Cache-Control", containsString("no-store")))
				.andExpect(content().string(containsString("\"activeIngredientId\":9007199254740993")))
				.andExpect(jsonPath("$[0].name").value("Parasetamol"));
		when(catalogs.activeIngredients()).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("down"));
		mvc.perform(get(BASE + "/catalog/active-ingredients").session(patient)).andExpect(status().isServiceUnavailable());
	}

	@Test
	void demographicAndCatalogWritesUseTheRealController() throws Exception {
		mvc.perform(write(put(BASE + "/demographics"), 0,
				"{\"birthDate\":null,\"sex\":null,\"pregnant\":false,\"breastfeeding\":null}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.pregnant").value(false)).andExpect(jsonPath("$.age").isEmpty());
		when(catalogs.resolve(Kind.CONDITION, 3)).thenReturn(new Condition(3, "2026-01", "1A00"));
		when(catalogs.resolve(Kind.ACTIVE, 3)).thenReturn(new ActiveAllergy(3));
		when(catalogs.resolve(Kind.EXCIPIENT, 3)).thenReturn(new ExcipientAllergy(3));
		mvc.perform(write(post(BASE + "/conditions"), 0, "{\"conditionId\":3}")).andExpect(status().isCreated())
				.andExpect(jsonPath("$.items[0].conditionId").value(3));
		mvc.perform(write(post(BASE + "/allergies/active"), 0, "{\"type\":\"ACTIVE\",\"activeIngredientId\":3}"))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.items[0].type").value("ACTIVE"));
		mvc.perform(write(post(BASE + "/allergies/excipient"), 0, "{\"type\":\"EXCIPIENT\",\"excipientId\":3}"))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.items[0].excipientId").value(3));
		mvc.perform(write(put(MEDS + "/status"), 0, "{\"status\":\"NONE_REPORTED\"}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NONE_REPORTED"));
	}

	@Test
	void numericPatientPrincipalWithoutValidatedSessionIsRefused() throws Exception {
		var token = new TestingAuthenticationToken("10", null, "ROLE_PATIENT");
		mvc.perform(get(BASE).with(authentication(token))).andExpect(status().isUnauthorized());
		verifyNoInteractions(registration, jdbc);
	}

	static List<Arguments> operations() throws Exception {
		var cases = new ArrayList<Arguments>();
		var paths = (Map<?, ?>) ProfileOpenApiContractTest.spec().get("paths");
		paths.forEach((path, methods) -> {
			// SCRUM-134 is another controller; ActiveAllergyAssessmentHttpTest runs the same access matrix on it.
			if (path.toString().startsWith("/profile/risk-assessment/")) return;
			((Map<?, ?>) methods).forEach((verb, operation) -> {
				var responses = (Map<?, ?>) ((Map<?, ?>) operation).get("responses");
				String success = responses.keySet().stream().map(Object::toString)
						.filter(code -> code.startsWith("2")).findFirst().orElseThrow();
				cases.add(Arguments.of(HttpMethod.valueOf(verb.toString().toUpperCase(Locale.ROOT)),
						"/api/v1" + path, Integer.parseInt(success)));
			});
		});
		assertThat(cases).hasSize(27);
		return cases;
	}

	@ParameterizedTest
	@MethodSource("operations")
	void documentedOperationChecksSessionAndReturnsDeclaredStatus(HttpMethod method, String path, int success) throws Exception {
		String uri = path.replace("{entryId}", entry.toString()) + (path.endsWith("/catalog/conditions") ? "?q=ag" : "");
		when(catalogs.conditions("ag")).thenReturn(List.of(new ConditionCatalog.Option(5, "ZZ05", "Beş")));
		when(catalogs.excipients()).thenReturn(List.of(new ExcipientCatalog.Option(3, "Sentetik")));
		mvc.perform(request(method, uri).with(csrf().asHeader())).andExpect(status().isUnauthorized());
		when(registration.isRegistered(10)).thenReturn(false);
		mvc.perform(request(method, uri).session(patient).with(csrf().asHeader()))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("TCKN_REQUIRED"));
		when(registration.isRegistered(10)).thenReturn(true);
		boolean edit = path.endsWith("{entryId}");
		var valid = request(method, uri).session(patient);
		when(products.units()).thenReturn(List.of(new ProfileMedicationCatalog.Unit(7, "mg")));
		if (method.equals(HttpMethod.GET)) {
			mvc.perform(head(uri).session(patient).content("")).andExpect(status().isOk())
					.andExpect(header().string("Cache-Control", containsString("no-store")));
			valid.content("");
		}
		if (!method.equals(HttpMethod.GET)) {
			mvc.perform(request(method, uri).session(patient)).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.code").value("CSRF_INVALID"));
			mvc.perform(request(method, uri).session(patient).content(new byte[8193]))
					.andExpect(status().is(413));
			write(valid, edit ? 5 : 0, mutationBody(method, path, edit));
			if (edit) valid.header("X-Entry-Version", "3");
		}
		var result = mvc.perform(valid).andExpect(handler().handlerType(ProfileController.class))
				.andExpect(status().is(success)).andExpect(header().string("Cache-Control", containsString("no-store")))
				.andExpect(content().string(not(containsString("sealed_payload"))))
				.andExpect(content().string(not(containsString("accountId"))));
		ProfileOpenApiContractTest.checkResponse(path.substring("/api/v1".length()), method.name().toLowerCase(Locale.ROOT),
				success, result.andReturn().getResponse().getContentAsByteArray());
		if (!uri.equals(BASE) && !uri.contains("/catalog/")) {
			result.andExpect(header().exists("ETag"));
		}
	}

	private String mutationBody(HttpMethod method, String path, boolean edit) throws Exception {
		if (path.endsWith("/status")) return "{\"status\":\"NONE_REPORTED\"}";
		if (path.endsWith("/demographics")) return "{\"birthDate\":null,\"sex\":null,\"pregnant\":false,\"breastfeeding\":null}";
		String section = path.substring(BASE.length()).replace("/{entryId}", "");
		Item item = switch (section) {
			case "/conditions" -> new Condition(3, "2026-01", "1A00");
			case "/allergies/active" -> new ActiveAllergy(3);
			case "/allergies/excipient" -> new ExcipientAllergy(3);
			case "/medications" -> null;
			default -> throw new AssertionError(section);
		};
		if (item != null) {
			when(catalogs.resolve(item.kind(), 3)).thenReturn(item);
			if (edit) seed(item);
		}
		else if (edit) seedMedication();
		if (method.equals(HttpMethod.DELETE)) return "";
		return switch (section) {
			case "/conditions" -> "{\"conditionId\":3}";
			case "/allergies/active" -> "{\"type\":\"ACTIVE\",\"activeIngredientId\":3}";
			case "/allergies/excipient" -> "{\"type\":\"EXCIPIENT\",\"excipientId\":3}";
			default -> edit ? DOSE : ADD;
		};
	}

	private void seedMedication() throws Exception {
		var item = new Medication(42, 4, new Dosage(BigDecimal.ONE, 7, FrequencyType.AS_NEEDED, null, null, null),
				"Historical", "mg");
		seed(item);
	}

	private void seed(Item item) throws Exception {
		var list = new Snapshot(item.kind(), 5, Status.PRESENT, List.of(new Entry(entry, 3, item)));
		row("patient_profile_list_state", new UUID(0, 0), "LIST/" + item.kind(), 5, list.manifest());
		row("patient_profile_entry", entry, "ENTRY/" + item.kind(), 3, item);
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	@ExtendWith(OutputCaptureExtension.class)
	void missingMemberOrInvalidTagFailsWithoutExposingEnvelope(boolean damageTag, CapturedOutput output) throws Exception {
		byte[] envelope = row("patient_profile_list_state", new UUID(0, 0), "LIST/MEDICATION", 5,
				new Manifest(Status.PRESENT, Map.of(entry, 3L)));
		if (damageTag) envelope[envelope.length - 1] ^= 1;
		String encoded = Base64.getEncoder().encodeToString(envelope);
		mvc.perform(get(MEDS).session(patient)).andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.code").value("PROFILE_INTERNAL_ERROR"))
				.andExpect(content().string(not(containsString(encoded))))
				.andExpect(content().string(not(containsString(entry.toString()))));
		assertThat(output.getAll()).doesNotContain(encoded, entry.toString());
		verify(jdbc, never()).update(anyString(), any(PreparedStatementSetter.class));
	}

	private final Map<String, ResultSet> stored = new java.util.HashMap<>();

	@Test
	void combinedReadRechecksRegistrationBeforeReadingAnySection() throws Exception {
		var example = (Map<?, ?>) ProfileOpenApiContractTest.at(ProfileOpenApiContractTest.spec(),
				"components", "responses", "TcknRequired", "content", "application/json", "example");
		when(registration.isRegistered(10)).thenReturn(false);
		mvc.perform(get(BASE).session(patient)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("TCKN_REQUIRED"))
				.andExpect(jsonPath("$.message").value(example.get("message")));
		when(registration.isRegistered(10)).thenReturn(true, false);
		mvc.perform(get(BASE).session(patient)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("TCKN_REQUIRED"))
				.andExpect(jsonPath("$.message").value(example.get("message")));
		verifyNoInteractions(jdbc, products, catalogs);
	}

	@Test
	void fullProfileReloadProjectsAllEncryptedSectionsOnlyForTheirOwner() throws Exception {
		row("patient_health_profile", new UUID(0, 0), "DEMOGRAPHICS", 2,
				new DemographicsInput.Demographics(java.time.LocalDate.of(1995, 1, 1), "test-only", false, true));
		seed(new Condition(12, "2026-01", "1A00"));
		seed(new ActiveAllergy(3));
		seed(new ExcipientAllergy(3));
		seedMedication();
		var result = mvc.perform(get(BASE).session(patient)).andExpect(status().isOk())
				.andExpect(jsonPath("$.demographics.birthDate").value("1995-01-01"))
				.andExpect(jsonPath("$.demographics.age").isNumber())
				.andExpect(jsonPath("$.demographics.sex").value("test-only"))
				.andExpect(jsonPath("$.demographics.pregnant").value(false))
				.andExpect(jsonPath("$.demographics.breastfeeding").value(true))
				.andExpect(jsonPath("$.conditions.items[0].catalogRelease").value("2026-01"))
				.andExpect(jsonPath("$.conditions.items[0].code").value("1A00"))
				.andExpect(jsonPath("$.allergies.active.items[0].activeIngredientId").value(3))
				.andExpect(jsonPath("$.allergies.excipient.items[0].excipientId").value(3))
				.andExpect(jsonPath("$.medications.items[0].productName").value("Historical"))
				.andExpect(jsonPath("$.medications.items[0].doseUnitCode").value("mg"))
				.andExpect(jsonPath("$.medications.items[0].frequencyType").value("AS_NEEDED"));
		ProfileOpenApiContractTest.checkResponse("/profile", "get", 200, result.andReturn().getResponse().getContentAsByteArray());
		verify(registration, times(2)).isRegistered(10); // HTTP gate and one storage check across five sections
		when(registration.isRegistered(11)).thenReturn(true);
		mvc.perform(get(BASE).session(AuthSecurityTestSupport.patient(context, 11))).andExpect(status().isOk())
				.andExpect(jsonPath("$.demographics.version").value(0))
				.andExpect(jsonPath("$.conditions.items").isEmpty())
				.andExpect(jsonPath("$.allergies.active.items").isEmpty())
				.andExpect(jsonPath("$.allergies.excipient.items").isEmpty())
				.andExpect(jsonPath("$.medications.items").isEmpty());
		verifyNoInteractions(products, catalogs);
	}

	private byte[] row(String table, UUID id, String purpose, long version, Object data) throws Exception {
		return row(10, table, id, purpose, version, data);
	}

	private byte[] row(long account, String table, UUID id, String purpose, long version, Object data) throws Exception {
		byte[] bytes = crypto.seal(new ProfileEncryptionService.Binding(account, purpose, id, version), data);
		var row = mock(ResultSet.class);
		stored.put(account + "/" + purpose, row);
		boolean state = !purpose.startsWith("ENTRY");
		if (!state) when(row.getString(1)).thenReturn(id.toString());
		when(row.getLong(state ? 1 : 2)).thenReturn(version);
		when(row.getBytes(state ? 2 : 3)).thenReturn(bytes);
		doAnswer(call -> {
			var ps = mock(PreparedStatement.class);
			call.getArgument(1, PreparedStatementSetter.class).setValues(ps);
			var owner = org.mockito.ArgumentCaptor.forClass(Long.class);
			verify(ps).setLong(eq(1), owner.capture());
			String key = "DEMOGRAPHICS";
			if (!table.equals("patient_health_profile")) {
				var kind = org.mockito.ArgumentCaptor.forClass(String.class);
				verify(ps).setString(eq(2), kind.capture());
				key = (state ? "LIST/" : "ENTRY/") + kind.getValue();
			}
			key = owner.getValue() + "/" + key;
			if (!stored.containsKey(key)) return List.of();
			return List.of(call.getArgument(2, RowMapper.class).mapRow(stored.get(key), 0));
		}).when(jdbc).query(contains("FROM " + table), any(PreparedStatementSetter.class), any(RowMapper.class));
		return bytes;
	}
}
