package com.pharmassist.backend.riskassessment;

import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Body of {@code POST /api/v1/profile/risk-assessment/active-ingredient-allergy}, decoded as a JSON map.
 *
 * <p>Exactly {@code medicationId} and {@code confirmed}; any other field, including an account id, is rejected,
 * never ignored. The account always comes from the session. Values must already have their JSON type:
 * {@code medicationId} is a decimal string without sign or leading zero, {@code confirmed} a JSON boolean.
 * Whether the product exists is not checked here.
 */
record ActiveAllergyAssessmentRequest(long medicationId, boolean confirmed) {

	static final String MEDICATION_ID = "medicationId";
	static final String CONFIRMED = "confirmed";
	static final Set<String> FIELDS = Set.of(MEDICATION_ID, CONFIRMED);

	/** At most 18 digits, so every accepted value fits a {@code long}. */
	private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,17}");

	ActiveAllergyAssessmentRequest {
		if (medicationId <= 0) {
			throw new Invalid(MEDICATION_ID);
		}
	}

	static ActiveAllergyAssessmentRequest parse(Map<String, Object> body) {
		if (body == null || !FIELDS.containsAll(body.keySet())) {
			throw new Invalid(null);
		}
		for (String field : new String[] { MEDICATION_ID, CONFIRMED }) {
			if (!body.containsKey(field)) {
				throw new Invalid(field);
			}
		}
		if (!(body.get(MEDICATION_ID) instanceof String id) || !ID.matcher(id).matches()) {
			throw new Invalid(MEDICATION_ID);
		}
		if (!(body.get(CONFIRMED) instanceof Boolean confirmed)) {
			throw new Invalid(CONFIRMED);
		}
		return new ActiveAllergyAssessmentRequest(Long.parseLong(id), confirmed);
	}

	@Override
	public String toString() {
		return "AssessmentRequest[redacted]";
	}

	/** A rejected body: 400 {@code INVALID_REQUEST}; {@code field} is null when no single field is at fault. */
	static final class Invalid extends RuntimeException {

		private static final long serialVersionUID = 1L;

		final String field;

		Invalid(String field) {
			super("INVALID_REQUEST", null, false, false);
			this.field = field;
		}
	}
}
