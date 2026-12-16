package com.pharmassist.backend.profile;

/**
 * JSON field names of the health profile request bodies: the API contract, kept in one place. Error responses
 * report these same names in their {@code field} property.
 */
final class ProfileJsonFields {

	static final String BIRTH_DATE = "birthDate";
	static final String SEX = "sex";
	static final String PREGNANT = "pregnant";
	static final String BREASTFEEDING = "breastfeeding";

	static final String CONDITION_ID = "conditionId";
	static final String INGREDIENT_ID = "ingredientId";

	static final String MEDICATION_ID = "medicationId";
	static final String DOSE_VALUE = "doseValue";
	static final String DOSE_UNIT_ID = "doseUnitId";
	static final String FREQUENCY_TYPE = "frequencyType";
	static final String DOSE_COUNT = "doseCount";
	static final String INTERVAL_VALUE = "intervalValue";
	static final String INTERVAL_UNIT = "intervalUnit";

	private ProfileJsonFields() {
	}
}
