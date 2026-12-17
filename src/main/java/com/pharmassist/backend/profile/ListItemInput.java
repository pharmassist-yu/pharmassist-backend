package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileJsonFields.CONDITION_ID;
import static com.pharmassist.backend.profile.ProfileJsonFields.INGREDIENT_ID;

import java.util.Map;
import java.util.Set;

/**
 * Parses condition selections and the legacy active ingredient input. The catalog resolver checks
 * eligibility in the write transaction. References and coding snapshots are encrypted at rest.
 */
final class ListItemInput {

	static final Set<String> CONDITION_FIELDS = Set.of(CONDITION_ID);
	static final Set<String> ALLERGY_FIELDS = Set.of(INGREDIENT_ID);

	private ListItemInput() {
	}

	/** {@code POST /api/v1/profile/conditions} accepts a shared condition catalog ID. */
	static long condition(Map<String, Object> body) {
		ProfileInput.requireExactly(body, CONDITION_FIELDS);
		return ProfileInput.requiredId(body, CONDITION_ID);
	}

	/** Legacy ingredientId body for {@code POST /api/v1/profile/allergies/active}. */
	static long allergy(Map<String, Object> body) {
		ProfileInput.requireExactly(body, ALLERGY_FIELDS);
		return ProfileInput.requiredId(body, INGREDIENT_ID);
	}
}
