package com.pharmassist.backend.riskassessment;

import static com.pharmassist.backend.riskassessment.AssessmentOpenApi.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AllergyListStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AssessmentStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.CheckCode;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.NoMatchBasis;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Reason;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Source;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.AllergyList;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.AllergyReference;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.Component;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.Product;

import tools.jackson.databind.json.JsonMapper;

/** Keeps the SCRUM-134 part of docs/openapi/profile-api.yaml in step with the implementation. */
class ActiveAllergyAssessmentOpenApiContractTest {

	private static final Map<String, Object> SPEC = spec();
	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Test
	void operationDocumentsEveryStatusItCanAnswer() {
		var responses = (Map<?, ?>) at(SPEC, "paths", PATH, "post", "responses");
		assertThat(strings(responses.keySet())).containsExactlyInAnyOrder("200", "400", "401", "403", "413", "415", "500", "503");
		assertThat(at(SPEC, "paths", PATH).toString()).doesNotContain("get=", "put=", "patch=", "delete=");
		assertThat(at(SPEC, "paths", PATH, "post", "parameters").toString()).contains("Csrf").doesNotContain("IfMatch");
		for (String name : List.of("ActiveAllergyAssessment", "ActiveAllergyAssessmentUnavailable", "AssessmentError")) {
			assertExampleMatches(SPEC, name);
		}
	}

	@Test
	void requestSchemaIsTheStrictParser() {
		var input = schema(SPEC, "ActiveAllergyAssessmentInput");
		assertThat(input.get("additionalProperties")).isEqualTo(false);
		assertThat(strings(input.get("required"))).containsExactlyInAnyOrderElementsOf(ActiveAllergyAssessmentRequest.FIELDS);
		assertThat(at(input, "properties", "medicationId", "pattern")).isEqualTo("^[1-9][0-9]{0,17}$");
		assertThat(at(input, "properties", "confirmed", "type")).isEqualTo("boolean");
	}

	@Test
	void enumsMatchTheJavaContract() {
		assertEnum(at(schema(SPEC, "ActiveAllergyAssessment"), "properties", "assessmentStatus", "enum"), AssessmentStatus.values());
		List<?> reasons = (List<?>) at(schema(SPEC, "ActiveAllergyAssessment"), "properties", "reason", "enum");
		assertThat(reasons.stream().filter(r -> r != null).map(String::valueOf).toList())
				.containsExactlyElementsOf(names(Reason.values()));
		assertEnum(at(schema(SPEC, "AssessmentUnavailableCheck"), "properties", "code", "enum"), CheckCode.values());
		assertEnum(at(schema(SPEC, "AssessmentNoMatch"), "properties", "basis", "enum"), NoMatchBasis.values());
		assertEnum(at(schema(SPEC, "AssessmentCheckedScope"), "properties", "allergyListStatus", "enum"), AllergyListStatus.values());
		assertThat(strings(at(schema(SPEC, "AssessmentCheckedScope"), "properties", "notChecked", "items", "enum")))
				.containsExactlyElementsOf(ActiveAllergyAssessmentResponse.NOT_CHECKED);
		assertThat(strings(at(schema(SPEC, "AssessmentNotice"), "properties", "code", "enum")))
				.containsExactly(AssessmentNotice.CODE);
	}

	@Test
	void everyResponseShapeTheRulesProduceIsDocumented() {
		var kub = new Source("31", "KÜB", "Sentetik", "https://example.invalid/kub", "2");
		var product = new Product(12, "Sentetik", 3, false, List.of(new Component(8, "a", null, null, false, null),
				new Component(9, "b", 90L, null, true, kub)));
		var shapes = List.of(
				ActiveAllergyRules.evaluate(product, new AllergyList(AllergyListStatus.PRESENT, Set.of(9L, 7L, 5L)),
						Map.of(9L, new AllergyReference(9, 90L, null, true), 7L, new AllergyReference(7, 90L, null, false))),
				ActiveAllergyRules.evaluate(new Product(12, "Sentetik", 3, true, List.of(new Component(9, "b", 90L, null, true, kub))),
						new AllergyList(AllergyListStatus.NONE_REPORTED, Set.of()), Map.of()),
				ActiveAllergyAssessmentResponse.notAssessed(Reason.NOT_CONFIRMED));
		for (var response : shapes) {
			assertMatches(SPEC, responseSchema(SPEC, 200), JSON.writeValueAsBytes(response));
		}
		assertMatches(SPEC, responseSchema(SPEC, 503),
				JSON.writeValueAsBytes(ActiveAllergyAssessmentResponse.notAssessed(Reason.PROFILE_UNAVAILABLE)));
		var error = new ActiveAllergyAssessmentController.ErrorBody("INVALID_REQUEST", "İstek geçersiz.", "confirmed",
				AssessmentNotice.CURRENT);
		for (int status : new int[] { 400, 415, 500 }) {
			assertMatches(SPEC, responseSchema(SPEC, status), JSON.writeValueAsBytes(error));
		}
	}

	private static void assertEnum(Object documented, Enum<?>[] values) {
		assertThat(strings(documented)).containsExactlyElementsOf(names(values));
	}

	private static List<String> strings(Object values) {
		return ((java.util.Collection<?>) values).stream().map(String::valueOf).toList();
	}

	private static List<String> names(Enum<?>[] values) {
		return Arrays.stream(values).map(Enum::name).toList();
	}
}
