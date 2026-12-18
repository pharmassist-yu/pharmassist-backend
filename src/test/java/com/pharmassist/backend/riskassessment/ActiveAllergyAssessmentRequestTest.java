package com.pharmassist.backend.riskassessment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** SCRUM-134: the request carries a string product id and a JSON boolean confirmation, and nothing else. */
class ActiveAllergyAssessmentRequestTest {

	@Test
	void validBodiesAreParsed() {
		assertThat(ActiveAllergyAssessmentRequest.parse(body("12", true)))
				.isEqualTo(new ActiveAllergyAssessmentRequest(12, true));
		assertThat(ActiveAllergyAssessmentRequest.parse(body("1", false)))
				.isEqualTo(new ActiveAllergyAssessmentRequest(1, false));
		assertThat(ActiveAllergyAssessmentRequest.parse(body("999999999999999999", true)).medicationId())
				.isEqualTo(999_999_999_999_999_999L);
	}

	static Stream<Arguments> invalidMedicationIds() {
		return Stream.of(Arguments.of(12), Arguments.of(12L), Arguments.of(BigInteger.TEN), Arguments.of(""),
				Arguments.of("0"), Arguments.of("012"), Arguments.of("-1"), Arguments.of("+1"), Arguments.of(" 12"),
				Arguments.of("12 "), Arguments.of("1.0"), Arguments.of("1e3"), Arguments.of("١٢"),
				Arguments.of("1000000000000000000"), Arguments.of(true), Arguments.of((Object) null));
	}

	@ParameterizedTest
	@MethodSource("invalidMedicationIds")
	void medicationIdMustBeAPositiveDecimalString(Object id) {
		assertRejected(body(id, true), "medicationId");
	}

	static Stream<Arguments> invalidConfirmations() {
		return Stream.of(Arguments.of("true"), Arguments.of(1), Arguments.of(0), Arguments.of("yes"),
				Arguments.of((Object) null));
	}

	@ParameterizedTest
	@MethodSource("invalidConfirmations")
	void confirmedMustBeAJsonBoolean(Object confirmed) {
		assertRejected(body("12", confirmed), "confirmed");
	}

	@Test
	void missingFieldsNameTheField() {
		Map<String, Object> noId = body("12", true);
		noId.remove("medicationId");
		assertRejected(noId, "medicationId");
		Map<String, Object> noConfirmation = body("12", true);
		noConfirmation.remove("confirmed");
		assertRejected(noConfirmation, "confirmed");
		assertRejected(new HashMap<>(), "medicationId");
	}

	@Test
	void accountIdAndOtherExtraFieldsAreRejected() {
		for (String extra : new String[] { "accountId", "patientId", "ingredientIds", "MedicationId" }) {
			Map<String, Object> body = body("12", true);
			body.put(extra, "7");
			assertRejected(body, null);
		}
	}

	@Test
	void missingBodyIsRejected() {
		assertRejected(null, null);
	}

	@Test
	void invalidRequestExceptionCarriesNoStackTraceOrValue() {
		var failure = new ActiveAllergyAssessmentRequest.Invalid("medicationId");
		assertThat(failure.getStackTrace()).isEmpty();
		assertThat(failure.getMessage()).isEqualTo("INVALID_REQUEST");
		assertThat(new ActiveAllergyAssessmentRequest(12, true).toString()).doesNotContain("12");
	}

	private static void assertRejected(Map<String, Object> body, String field) {
		assertThatThrownBy(() -> ActiveAllergyAssessmentRequest.parse(body))
				.isInstanceOfSatisfying(ActiveAllergyAssessmentRequest.Invalid.class,
						failure -> assertThat(failure.field).isEqualTo(field));
	}

	private static Map<String, Object> body(Object medicationId, Object confirmed) {
		Map<String, Object> body = new HashMap<>();
		body.put("medicationId", medicationId);
		body.put("confirmed", confirmed);
		return body;
	}
}
