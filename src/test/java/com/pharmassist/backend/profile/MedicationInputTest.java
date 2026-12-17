package com.pharmassist.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.pharmassist.backend.profile.MedicationInput.FrequencyType;
import com.pharmassist.backend.profile.MedicationInput.IntervalRule;
import com.pharmassist.backend.profile.MedicationInput.IntervalUnit;
import com.pharmassist.backend.profile.MedicationInput.Limits;

/** SCRUM-133: medication dose, dose unit and frequency parsing. */
class MedicationInputTest {

	/**
	 * Test fixture only, deliberately unlike any proposed value: the real ranges are product decision K7. The
	 * tests check that the supplied limits are applied, not what the limits are.
	 */
	private static final Limits LIMITS = new Limits(new BigDecimal("500"), 6,
			Map.of(IntervalUnit.HOUR, new IntervalRule(12, true), IntervalUnit.DAY, new IntervalRule(30, false),
					IntervalUnit.WEEK, new IntervalRule(4, false), IntervalUnit.MONTH, new IntervalRule(6, false)));

	@Test
	void parsesANewRegularMedication() {
		var medication = MedicationInput.newMedication(newBody(42, "2.5", 3, "REGULAR", 2, 1, "DAY"), LIMITS);
		assertThat(medication.medicationId()).isEqualTo(42L);
		var dosage = medication.dosage();
		assertThat(dosage.doseValue()).isEqualByComparingTo("2.5");
		assertThat(dosage.doseUnitId()).isEqualTo(3L);
		assertThat(dosage.frequencyType()).isEqualTo(FrequencyType.REGULAR);
		assertThat(dosage.doseCount()).isEqualTo(2);
		assertThat(dosage.intervalValue()).isEqualTo(1);
		assertThat(dosage.intervalUnit()).isEqualTo(IntervalUnit.DAY);
	}

	@Test
	void asNeededMayOmitTheFrequencyValues() {
		var dosage = MedicationInput.dosage(dosageBody("1", 3, "AS_NEEDED", null, null, null), LIMITS);
		assertThat(dosage.frequencyType()).isEqualTo(FrequencyType.AS_NEEDED);
		assertThat(dosage.doseCount()).isNull();
		assertThat(dosage.intervalValue()).isNull();
		assertThat(dosage.intervalUnit()).isNull();
	}

	@Test
	void asNeededMayAlsoCarryTheFrequencyValuesWithinTheLimits() {
		assertThat(MedicationInput.dosage(dosageBody("1", 3, "AS_NEEDED", 1, 6, "HOUR"), LIMITS).intervalUnit())
				.isEqualTo(IntervalUnit.HOUR);
		assertRejected(dosageBody("1", 3, "AS_NEEDED", 1, 13, "HOUR"), ProfileError.FREQUENCY_INVALID, "intervalValue");
	}

	@Test
	void regularRequiresTheFrequencyValues() {
		assertRejected(dosageBody("1", 3, "REGULAR", null, null, null), ProfileError.FREQUENCY_INVALID, "doseCount");
	}

	@Test
	void frequencyValuesAreAllOrNone() {
		assertRejected(dosageBody("1", 3, "AS_NEEDED", 1, null, null), ProfileError.FREQUENCY_INVALID, "intervalValue");
		assertRejected(dosageBody("1", 3, "REGULAR", 1, 2, null), ProfileError.FREQUENCY_INVALID, "intervalUnit");
		assertRejected(dosageBody("1", 3, "AS_NEEDED", null, null, "DAY"), ProfileError.FREQUENCY_INVALID, "doseCount");
	}

	@Test
	void suppliedDoseCountLimitIsApplied() {
		assertThat(MedicationInput.dosage(dosageBody("1", 3, "REGULAR", 6, 1, "DAY"), LIMITS)).isNotNull();
		assertRejected(dosageBody("1", 3, "REGULAR", 7, 1, "DAY"), ProfileError.FREQUENCY_INVALID, "doseCount");
		assertRejected(dosageBody("1", 3, "REGULAR", 0, 1, "DAY"), ProfileError.FREQUENCY_INVALID, "doseCount");
		assertRejected(dosageBody("1", 3, "REGULAR", Long.MAX_VALUE, 1, "DAY"), ProfileError.FREQUENCY_INVALID,
				"doseCount");
	}

	@Test
	void extremePositiveExponentIsRejectedBeforeScaleNormalization() {
		assertRejected(dosageBody("100E+2147483647", 3, "AS_NEEDED", null, null, null),
				ProfileError.DOSE_OUT_OF_RANGE, "doseValue");
		assertThat(ProfileStorageLimits.fitsDoseIntegerDigits(new BigDecimal("1E+2147483647"))).isFalse();
	}

	@Test
	void suppliedIntervalRangeIsAppliedPerUnit() {
		assertThat(MedicationInput.dosage(dosageBody("1", 3, "REGULAR", 1, 30, "DAY"), LIMITS)).isNotNull();
		assertRejected(dosageBody("1", 3, "REGULAR", 1, 31, "DAY"), ProfileError.FREQUENCY_INVALID, "intervalValue");
		assertThat(MedicationInput.dosage(dosageBody("1", 3, "REGULAR", 1, 4, "WEEK"), LIMITS)).isNotNull();
		assertRejected(dosageBody("1", 3, "REGULAR", 1, 5, "WEEK"), ProfileError.FREQUENCY_INVALID, "intervalValue");
		assertRejected(dosageBody("1", 3, "REGULAR", 1, 0, "MONTH"), ProfileError.FREQUENCY_INVALID, "intervalValue");
	}

	@Test
	void singleDoseOnlyRuleIsApplied() {
		assertThat(MedicationInput.dosage(dosageBody("1", 3, "REGULAR", 1, 8, "HOUR"), LIMITS)).isNotNull();
		assertRejected(dosageBody("1", 3, "REGULAR", 2, 8, "HOUR"), ProfileError.FREQUENCY_INVALID, "doseCount");
	}

	@ParameterizedTest
	@ValueSource(strings = { "regular", "DAILY", " REGULAR", "" })
	void frequencyTypeMustBeAKnownConstant(String frequencyType) {
		assertRejected(dosageBody("1", 3, frequencyType, 1, 1, "DAY"), ProfileError.VALUE_NOT_ALLOWED, "frequencyType");
	}

	@ParameterizedTest
	@ValueSource(strings = { "day", "YEAR", "MINUTE", "" })
	void intervalUnitMustBeAKnownConstant(String intervalUnit) {
		assertRejected(dosageBody("1", 3, "REGULAR", 1, 1, intervalUnit), ProfileError.VALUE_NOT_ALLOWED,
				"intervalUnit");
	}

	@Test
	void frequencyTypeIsRequired() {
		assertRejected(dosageBody("1", 3, null, null, null, null), ProfileError.INVALID_REQUEST, "frequencyType");
	}

	@Test
	void doseKeepsUpToThreeDecimalPlacesAndDropsTrailingZeros() {
		assertThat(dose("0.001")).isEqualTo(new BigDecimal("0.001"));
		assertThat(dose("2.500")).isEqualTo(new BigDecimal("2.5"));
		assertThat(dose("100")).isEqualTo(new BigDecimal("100"));
		assertThat(dose(new BigDecimal("1E+2"))).isEqualTo(new BigDecimal("100"));
		assertThat(MedicationInput.dosage(dosageBody(250, 3, "AS_NEEDED", null, null, null), LIMITS).doseValue())
				.isEqualTo(new BigDecimal("250"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "1.2345", "0.0004", "2.5001" })
	void moreThanThreeDecimalPlacesAreRejectedInsteadOfRounded(String dose) {
		assertRejected(dosageBody(dose, 3, "AS_NEEDED", null, null, null), ProfileError.DOSE_PRECISION_EXCEEDED,
				"doseValue");
	}

	@ParameterizedTest
	@ValueSource(strings = { "0", "0.000", "-1", "500.001", "501" })
	void doseMustBePositiveAndWithinTheSuppliedMaximum(String dose) {
		assertRejected(dosageBody(dose, 3, "AS_NEEDED", null, null, null), ProfileError.DOSE_OUT_OF_RANGE, "doseValue");
	}

	@Test
	void doseMayEqualTheSuppliedMaximum() {
		assertThat(dose("500.000")).isEqualByComparingTo("500");
	}

	@Test
	void doseBeyondTheColumnCapacityIsRejectedWhateverTheLimit() {
		Limits huge = new Limits(new BigDecimal("1E+12"), 6, LIMITS.intervals());
		assertThat(MedicationInput.dosage(dosageBody("9999999.999", 3, "AS_NEEDED", null, null, null), huge))
				.isNotNull();
		assertRejected(dosageBody("10000000", 3, "AS_NEEDED", null, null, null), huge, ProfileError.DOSE_OUT_OF_RANGE,
				"doseValue");
	}

	@Test
	void doseMustBeADecimalOrWholeJsonNumber() {
		Map<String, Object> asDouble = dosageBody("1", 3, "AS_NEEDED", null, null, null);
		asDouble.put("doseValue", 0.1d);
		assertRejected(asDouble, ProfileError.INVALID_REQUEST, "doseValue");
		Map<String, Object> asText = dosageBody("1", 3, "AS_NEEDED", null, null, null);
		asText.put("doseValue", "1");
		assertRejected(asText, ProfileError.INVALID_REQUEST, "doseValue");
		assertRejected(dosageBody(null, 3, "AS_NEEDED", null, null, null), ProfileError.INVALID_REQUEST, "doseValue");
	}

	@Test
	void doseUnitIdMustBeAPositiveWholeNumber() {
		assertRejected(dosageBody("1", 0, "AS_NEEDED", null, null, null), ProfileError.INVALID_REQUEST, "doseUnitId");
		assertRejected(dosageBody("1", null, "AS_NEEDED", null, null, null), ProfileError.INVALID_REQUEST, "doseUnitId");
		Map<String, Object> asText = dosageBody("1", 3, "AS_NEEDED", null, null, null);
		asText.put("doseUnitId", "mg");
		assertRejected(asText, ProfileError.INVALID_REQUEST, "doseUnitId");
	}

	@Test
	void frequencyNumbersMustBeWholeJsonNumbers() {
		Map<String, Object> fractional = dosageBody("1", 3, "REGULAR", 1, 1, "DAY");
		fractional.put("doseCount", new BigDecimal("1.5"));
		assertRejected(fractional, ProfileError.INVALID_REQUEST, "doseCount");
		Map<String, Object> text = dosageBody("1", 3, "REGULAR", 1, 1, "DAY");
		text.put("intervalValue", "1");
		assertRejected(text, ProfileError.INVALID_REQUEST, "intervalValue");
	}

	@Test
	void medicationIdIsRequiredWhenAddingAndRejectedWhenReplacingTheDosage() {
		Map<String, Object> missingId = newBody(42, "1", 3, "AS_NEEDED", null, null, null);
		missingId.remove("medicationId");
		assertThatThrownBy(() -> MedicationInput.newMedication(missingId, LIMITS))
				.isInstanceOfSatisfying(ProfileInputException.class, failure -> {
					assertThat(failure.error).isEqualTo(ProfileError.INVALID_REQUEST);
					assertThat(failure.field).isEqualTo("medicationId");
				});
		assertRejected(newBody(42, "1", 3, "AS_NEEDED", null, null, null), ProfileError.INVALID_REQUEST, null);
		assertThatThrownBy(() -> MedicationInput.newMedication(newBody(-1, "1", 3, "AS_NEEDED", null, null, null),
				LIMITS)).isInstanceOf(ProfileInputException.class);
	}

	@ParameterizedTest
	@ValueSource(strings = { "doseValue", "doseUnitId", "frequencyType", "doseCount", "intervalValue", "intervalUnit" })
	void everyFieldMustBePresentEvenWhenNull(String field) {
		Map<String, Object> body = dosageBody("1", 3, "AS_NEEDED", null, null, null);
		body.remove(field);
		assertRejected(body, ProfileError.INVALID_REQUEST, field);
	}

	@ParameterizedTest
	@ValueSource(strings = { "version", "productKey", "note", "accountId" })
	void extraFieldsAreRejected(String field) {
		Map<String, Object> body = dosageBody("1", 3, "AS_NEEDED", null, null, null);
		body.put(field, null);
		assertRejected(body, ProfileError.INVALID_REQUEST, null);
	}

	@Test
	void limitsMustBeCompleteAndPositive() {
		assertThatThrownBy(() -> new Limits(new BigDecimal("500"), 6,
				Map.of(IntervalUnit.DAY, new IntervalRule(30, false)))).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new Limits(BigDecimal.ZERO, 6, LIMITS.intervals()))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new Limits(new BigDecimal("500"), 0, LIMITS.intervals()))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new IntervalRule(0, false)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> MedicationInput.dosage(dosageBody("1", 3, "AS_NEEDED", null, null, null), null))
				.isInstanceOf(NullPointerException.class);
	}

	@Test
	void toStringRedactsHealthData() {
		var medication = MedicationInput.newMedication(newBody(42, "2.5", 3, "REGULAR", 2, 1, "DAY"), LIMITS);
		assertThat(medication.toString()).doesNotContain("42").doesNotContain("2.5");
		assertThat(medication.dosage().toString()).doesNotContain("2.5").doesNotContain("REGULAR");
	}

	@Test
	void extremeExponentsAreRejectedWithoutExpandingTheValue() {
		assertRejected(dosageBody("1E+999999999", 3, "AS_NEEDED", null, null, null), ProfileError.DOSE_OUT_OF_RANGE,
				"doseValue");
		assertRejected(dosageBody("1E-999999999", 3, "AS_NEEDED", null, null, null),
				ProfileError.DOSE_PRECISION_EXCEEDED, "doseValue");
	}

	private static BigDecimal dose(Object value) {
		Map<String, Object> body = dosageBody("1", 3, "AS_NEEDED", null, null, null);
		body.put("doseValue", value instanceof String text ? new BigDecimal(text) : value);
		return MedicationInput.dosage(body, LIMITS).doseValue();
	}

	private static void assertRejected(Map<String, Object> body, ProfileError error, String field) {
		assertRejected(body, LIMITS, error, field);
	}

	private static void assertRejected(Map<String, Object> body, Limits limits, ProfileError error, String field) {
		assertThatThrownBy(() -> MedicationInput.dosage(body, limits))
				.isInstanceOfSatisfying(ProfileInputException.class, failure -> {
					assertThat(failure.error).isEqualTo(error);
					assertThat(failure.field).isEqualTo(field);
				});
	}

	/** {@code doseValue} given as text becomes a {@link BigDecimal}, as the request parser will provide it. */
	private static Map<String, Object> dosageBody(Object doseValue, Object doseUnitId, String frequencyType,
			Object doseCount, Object intervalValue, String intervalUnit) {
		Map<String, Object> body = new HashMap<>();
		body.put("doseValue", doseValue instanceof String text ? new BigDecimal(text) : doseValue);
		body.put("doseUnitId", doseUnitId);
		body.put("frequencyType", frequencyType);
		body.put("doseCount", doseCount);
		body.put("intervalValue", intervalValue);
		body.put("intervalUnit", intervalUnit);
		return body;
	}

	private static Map<String, Object> newBody(Object medicationId, Object doseValue, Object doseUnitId,
			String frequencyType, Object doseCount, Object intervalValue, String intervalUnit) {
		Map<String, Object> body = dosageBody(doseValue, doseUnitId, frequencyType, doseCount, intervalValue,
				intervalUnit);
		body.put("medicationId", medicationId);
		return body;
	}
}
