package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileJsonFields.DOSE_COUNT;
import static com.pharmassist.backend.profile.ProfileJsonFields.DOSE_UNIT_ID;
import static com.pharmassist.backend.profile.ProfileJsonFields.DOSE_VALUE;
import static com.pharmassist.backend.profile.ProfileJsonFields.FREQUENCY_TYPE;
import static com.pharmassist.backend.profile.ProfileJsonFields.INTERVAL_UNIT;
import static com.pharmassist.backend.profile.ProfileJsonFields.INTERVAL_VALUE;
import static com.pharmassist.backend.profile.ProfileJsonFields.MEDICATION_ID;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Validates dose and frequency before encryption. V7 stores the encrypted entry as a blob.
 * The caller supplies technical bounds through {@link Limits}. Clinical ranges (K7) remain open.
 */
final class MedicationInput {

	static final Set<String> DOSAGE_FIELDS = Set.of(DOSE_VALUE, DOSE_UNIT_ID, FREQUENCY_TYPE, DOSE_COUNT,
			INTERVAL_VALUE, INTERVAL_UNIT);
	static final Set<String> NEW_MEDICATION_FIELDS = with(DOSAGE_FIELDS, MEDICATION_ID);

	enum FrequencyType {
		REGULAR, AS_NEEDED
	}

	enum IntervalUnit {
		HOUR, DAY, WEEK, MONTH
	}

	/**
	 * The K7 range for one interval unit: {@code intervalValue} runs from 1 to {@code maxValue}. With
	 * {@code singleDoseOnly}, {@code doseCount} must be 1.
	 */
	record IntervalRule(int maxValue, boolean singleDoseOnly) {
		IntervalRule {
			if (maxValue < 1) {
				throw new IllegalArgumentException("maxValue must be at least 1");
			}
		}
	}

	/** The K7 limits. {@code doseCount} runs from 1 to {@code maxDoseCount}; every interval unit needs a rule. */
	record Limits(BigDecimal maxDoseValue, int maxDoseCount, Map<IntervalUnit, IntervalRule> intervals) {
		Limits {
			Objects.requireNonNull(maxDoseValue, "maxDoseValue");
			if (maxDoseValue.signum() <= 0 || maxDoseCount < 1) {
				throw new IllegalArgumentException("Limits must be positive");
			}
			if (intervals == null || !intervals.keySet().equals(EnumSet.allOf(IntervalUnit.class))) {
				throw new IllegalArgumentException("Every interval unit needs a rule");
			}
			intervals = Map.copyOf(intervals);
		}
	}

	/** Either all three frequency values are set or none; REGULAR requires them. */
	record Dosage(BigDecimal doseValue, long doseUnitId, FrequencyType frequencyType, Integer doseCount,
			Integer intervalValue, IntervalUnit intervalUnit) {
		@Override
		public String toString() {
			return "Dosage[redacted]";
		}
	}

	record NewMedication(long medicationId, Dosage dosage) {
		@Override
		public String toString() {
			return "NewMedication[redacted]";
		}
	}

	private MedicationInput() {
	}

	/** {@code POST /api/v1/profile/medications}. Whether the product is current is checked against the database. */
	static NewMedication newMedication(Map<String, Object> body, Limits limits) {
		ProfileInput.requireExactly(body, NEW_MEDICATION_FIELDS);
		long medicationId = ProfileInput.requiredId(body, MEDICATION_ID);
		return new NewMedication(medicationId, parseDosage(body, limits));
	}

	/** {@code PUT /api/v1/profile/medications/{id}}: replaces the dose and frequency of a recorded medication. */
	static Dosage dosage(Map<String, Object> body, Limits limits) {
		ProfileInput.requireExactly(body, DOSAGE_FIELDS);
		return parseDosage(body, limits);
	}

	private static Dosage parseDosage(Map<String, Object> body, Limits limits) {
		Objects.requireNonNull(limits, "limits");
		BigDecimal doseValue = doseValue(body.get(DOSE_VALUE), limits);
		long doseUnitId = ProfileInput.requiredId(body, DOSE_UNIT_ID);
		FrequencyType frequencyType = ProfileInput.optionalConstant(body, FREQUENCY_TYPE, FrequencyType.class);
		if (frequencyType == null) {
			throw new ProfileInputException(ProfileError.INVALID_REQUEST, FREQUENCY_TYPE);
		}
		Long doseCount = ProfileInput.optionalWholeNumber(body, DOSE_COUNT);
		Long intervalValue = ProfileInput.optionalWholeNumber(body, INTERVAL_VALUE);
		IntervalUnit intervalUnit = ProfileInput.optionalConstant(body, INTERVAL_UNIT, IntervalUnit.class);

		if (doseCount == null || intervalValue == null || intervalUnit == null) {
			String missing = doseCount == null ? DOSE_COUNT : intervalValue == null ? INTERVAL_VALUE : INTERVAL_UNIT;
			boolean noneSet = doseCount == null && intervalValue == null && intervalUnit == null;
			if (!noneSet || frequencyType == FrequencyType.REGULAR) {
				throw new ProfileInputException(ProfileError.FREQUENCY_INVALID, missing);
			}
			return new Dosage(doseValue, doseUnitId, frequencyType, null, null, null);
		}
		IntervalRule rule = limits.intervals().get(intervalUnit);
		if (doseCount < 1 || doseCount > limits.maxDoseCount() || (rule.singleDoseOnly() && doseCount != 1)) {
			throw new ProfileInputException(ProfileError.FREQUENCY_INVALID, DOSE_COUNT);
		}
		if (intervalValue < 1 || intervalValue > rule.maxValue()) {
			throw new ProfileInputException(ProfileError.FREQUENCY_INVALID, INTERVAL_VALUE);
		}
		return new Dosage(doseValue, doseUnitId, frequencyType, doseCount.intValue(), intervalValue.intValue(),
				intervalUnit);
	}

	/**
	 * Accepts {@link BigDecimal} or a whole number only. A {@code Double} is refused: it may already have lost
	 * precision (0.1), so the request parser must read decimals as {@code BigDecimal}. Excess decimal places are
	 * rejected to preserve the API's exact dose precision without rounding.
	 */
	private static BigDecimal doseValue(Object value, Limits limits) {
		BigDecimal dose;
		if (value instanceof BigDecimal decimal) {
			dose = decimal;
		}
		else if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
			dose = BigDecimal.valueOf(((Number) value).longValue());
		}
		else if (value instanceof BigInteger big) {
			dose = new BigDecimal(big);
		}
		else {
			throw new ProfileInputException(ProfileError.INVALID_REQUEST, DOSE_VALUE);
		}
		// Extreme positive exponents can overflow stripTrailingZeros before the range check.
		if (dose.signum() <= 0 || !ProfileStorageLimits.fitsDoseIntegerDigits(dose)) {
			throw new ProfileInputException(ProfileError.DOSE_OUT_OF_RANGE, DOSE_VALUE);
		}
		BigDecimal stripped = dose.stripTrailingZeros();
		// Exact decimal representation shared with encrypted record validation.
		if (!ProfileStorageLimits.fitsDoseScale(stripped)) {
			throw new ProfileInputException(ProfileError.DOSE_PRECISION_EXCEEDED, DOSE_VALUE);
		}
		// Caller-supplied upper bound.
		if (stripped.compareTo(limits.maxDoseValue()) > 0) {
			throw new ProfileInputException(ProfileError.DOSE_OUT_OF_RANGE, DOSE_VALUE);
		}
		return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
	}

	private static Set<String> with(Set<String> fields, String extra) {
		Set<String> all = new HashSet<>(fields);
		all.add(extra);
		return Set.copyOf(all);
	}
}
