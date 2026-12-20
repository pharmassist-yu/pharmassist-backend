package com.pharmassist.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** SCRUM-133: condition and allergy list entries carry only a catalog id. */
class ListItemInputTest {

	@Test
	void conditionAndAllergyIdsAreParsed() {
		assertThat(ListItemInput.condition(body("conditionId", 7))).isEqualTo(7L);
		assertThat(ListItemInput.allergy(body("ingredientId", 12L))).isEqualTo(12L);
		assertThat(ListItemInput.allergy(body("ingredientId", BigInteger.valueOf(Long.MAX_VALUE))))
				.isEqualTo(Long.MAX_VALUE);
	}

	static Stream<Arguments> invalidIds() {
		return Stream.of(Arguments.of(0), Arguments.of(-1), Arguments.of(1.0), Arguments.of(new BigDecimal("3")),
				Arguments.of("3"), Arguments.of(true), Arguments.of(BigInteger.ONE.shiftLeft(63)),
				Arguments.of((Object) null));
	}

	@ParameterizedTest
	@MethodSource("invalidIds")
	void idsMustBePositiveWholeJsonNumbers(Object id) {
		assertRejected(ListItemInput::condition, body("conditionId", id), ProfileError.INVALID_REQUEST, "conditionId");
		assertRejected(ListItemInput::allergy, body("ingredientId", id), ProfileError.INVALID_REQUEST, "ingredientId");
	}

	@Test
	void freeTextAndOtherExtraFieldsAreRejected() {
		Map<String, Object> condition = body("conditionId", 7);
		condition.put("note", "metin");
		assertRejected(ListItemInput::condition, condition, ProfileError.INVALID_REQUEST, null);
		Map<String, Object> allergy = body("ingredientId", 7);
		allergy.put("severity", "HIGH");
		assertRejected(ListItemInput::allergy, allergy, ProfileError.INVALID_REQUEST, null);
	}

	@Test
	void theIdFieldOfTheOtherListIsNotAccepted() {
		assertRejected(ListItemInput::condition, body("ingredientId", 7), ProfileError.INVALID_REQUEST, null);
		assertRejected(ListItemInput::allergy, body("conditionId", 7), ProfileError.INVALID_REQUEST, null);
	}

	@Test
	void missingIdOrBodyIsRejected() {
		assertRejected(ListItemInput::condition, new HashMap<>(), ProfileError.INVALID_REQUEST, "conditionId");
		assertRejected(ListItemInput::allergy, null, ProfileError.INVALID_REQUEST, null);
	}

	private static void assertRejected(Function<Map<String, Object>, Long> parser, Map<String, Object> body,
			ProfileError error, String field) {
		assertThatThrownBy(() -> parser.apply(body)).isInstanceOfSatisfying(ProfileInputException.class, failure -> {
			assertThat(failure.error).isEqualTo(error);
			assertThat(failure.field).isEqualTo(field);
		});
	}

	private static Map<String, Object> body(String field, Object value) {
		Map<String, Object> body = new HashMap<>();
		body.put(field, value);
		return body;
	}
}
