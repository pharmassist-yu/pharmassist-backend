package com.pharmassist.backend.riskassessment;

import static com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.CheckCode.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AllergyListStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AssessmentStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.CheckCode;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.CheckedComponent;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.CheckedScope;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.NoMatch;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.NoMatchBasis;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Pair;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.UnavailableCheck;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Verification;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Warning;

/**
 * SCRUM-134 rules for a confirmed, visible product: pure and deterministic, with no database, HTTP or clock.
 *
 * <p>Only active ingredients are compared, by catalog identity. Excipients, interactions, equivalents, dose and
 * cross-reactivity are out of scope.
 *
 * <p>The result is decided over <em>every</em> (allergy, component) pair:
 * <ol>
 * <li>Same ingredient id: a warning. Moiety data is not consulted, so a missing mapping never suppresses it.</li>
 * <li>Either side has no moiety, or its moiety record itself points further (a chain): the relation is unknown,
 * {@code MOIETY_MAPPING_MISSING}. An empty {@code moiety_ingredient_id} may mean "this is the parent molecule"
 * or "not mapped yet"; the schema cannot tell them apart, so it is treated as unknown.</li>
 * <li>Same moiety, or one side is the other's moiety: related but not evaluated,
 * {@code MOIETY_MATCH_NOT_EVALUATED}. No warning is inferred from a moiety.</li>
 * <li>Otherwise: both moieties are known and different, so the pair does not block completion.</li>
 * </ol>
 * A single pair in class 2 or 3 makes the whole result {@code INCOMPLETE}, whatever the other pairs show.
 */
final class ActiveAllergyRules {

	private ActiveAllergyRules() {
	}

	/** Patient-confirmed product as the catalog shows it; {@code recordVerified} is SCRUM-111 VALIDATION_STATUS. */
	record Product(long id, String name, long datasetVersionId, boolean recordVerified, List<Component> components) {
		Product {
			positive(id);
			positive(datasetVersionId);
			components = List.copyOf(components);
			Set<Long> seen = new HashSet<>();
			for (Component component : components) {
				if (!seen.add(component.ingredientId())) {
					throw new IllegalArgumentException("duplicate component");
				}
			}
		}
	}

	/**
	 * An active ingredient row of the product. {@code verified} is the SCRUM-111 INGREDIENT_STATUS; AMBIGUOUS and
	 * unapproved VERIFIED rows arrive as false. {@code source} is the current KÜB source, or null.
	 * {@code moietyOfMoietyId} is the {@code moiety_ingredient_id} of the moiety record itself.
	 */
	record Component(long ingredientId, String name, Long moietyId, Long moietyOfMoietyId, boolean verified,
			ActiveAllergyAssessmentResponse.Source source) implements Ingredient {
		Component { positive(ingredientId); }
	}

	/** A catalog entry for an allergy id in the patient's list; retired entries are still matched. */
	record AllergyReference(long ingredientId, Long moietyId, Long moietyOfMoietyId, boolean retired)
			implements Ingredient {
		AllergyReference { positive(ingredientId); }
		@Override public String toString() { return "AllergyReference[redacted]"; }
	}

	/** The patient's active ingredient allergy list: ids are present exactly when the status is PRESENT. */
	record AllergyList(AllergyListStatus status, Set<Long> ingredientIds) {
		AllergyList {
			Objects.requireNonNull(status);
			ingredientIds = Set.copyOf(ingredientIds);
			if ((status == AllergyListStatus.PRESENT) == ingredientIds.isEmpty()) {
				throw new IllegalArgumentException("allergy list state");
			}
			ingredientIds.forEach(ActiveAllergyRules::positive);
		}
		@Override public String toString() { return "AllergyList[redacted]"; }
	}

	sealed interface Ingredient permits Component, AllergyReference {
		long ingredientId();
		Long moietyId();
		Long moietyOfMoietyId();
	}

	enum PairClass { EXACT_MATCH, MAPPING_MISSING, MOIETY_RELATED, UNRELATED }

	static PairClass classify(Ingredient allergy, Ingredient component) {
		if (allergy.ingredientId() == component.ingredientId()) {
			return PairClass.EXACT_MATCH;
		}
		if (!singleLevel(allergy) || !singleLevel(component)) {
			return PairClass.MAPPING_MISSING;
		}
		long a = allergy.moietyId();
		long c = component.moietyId();
		if (a == c || a == component.ingredientId() || c == allergy.ingredientId()) {
			return PairClass.MOIETY_RELATED;
		}
		return PairClass.UNRELATED;
	}

	/** A known, one-level mapping: the moiety record is a parent (no moiety, or itself). */
	private static boolean singleLevel(Ingredient ingredient) {
		Long moiety = ingredient.moietyId();
		Long next = ingredient.moietyOfMoietyId();
		return moiety != null && (next == null || next.equals(moiety));
	}

	/**
	 * Assess a product the patient confirmed and the catalog shows. {@code references} holds the catalog entries
	 * of the allergy ids that exist; an id without one is {@code ALLERGY_REFERENCE_UNKNOWN} and forms no pair.
	 */
	static ActiveAllergyAssessmentResponse evaluate(Product product, AllergyList allergies,
			Map<Long, AllergyReference> references) {
		Objects.requireNonNull(product);
		Objects.requireNonNull(allergies);
		Objects.requireNonNull(references);
		Map<CheckCode, TreeSet<Long>> ids = new EnumMap<>(CheckCode.class);
		Map<CheckCode, TreeSet<long[]>> pairs = new EnumMap<>(CheckCode.class);
		List<Warning> warnings = new ArrayList<>();
		List<Component> components = product.components().stream()
				.sorted(Comparator.comparingLong(Component::ingredientId)).toList();

		if (!product.recordVerified()) {
			ids.computeIfAbsent(PRODUCT_RECORD_NOT_VERIFIED, k -> new TreeSet<>());
		}
		if (components.isEmpty()) {
			ids.computeIfAbsent(NO_COMPONENTS, k -> new TreeSet<>());
		}
		for (Component component : components) {
			if (!component.verified()) {
				add(ids, COMPONENT_NOT_VERIFIED, component.ingredientId());
			}
			if (component.source() == null) {
				add(ids, COMPONENT_SOURCE_MISSING, component.ingredientId());
			}
		}

		List<AllergyReference> checked = new ArrayList<>();
		if (allergies.status() == AllergyListStatus.NOT_RECORDED) {
			ids.computeIfAbsent(ALLERGY_LIST_NOT_RECORDED, k -> new TreeSet<>());
		}
		for (long id : new TreeSet<>(allergies.ingredientIds())) {
			AllergyReference reference = references.get(id);
			if (reference == null) {
				add(ids, ALLERGY_REFERENCE_UNKNOWN, id);
			} else if (reference.ingredientId() != id) {
				throw new IllegalArgumentException("reference key");
			} else {
				checked.add(reference);
			}
		}

		// Components first, then allergies: the wire order of warnings and pairs.
		for (Component component : components) {
			for (AllergyReference allergy : checked) {
				switch (classify(allergy, component)) {
					case EXACT_MATCH -> warnings.add(warning(allergy, component));
					case MAPPING_MISSING -> pair(pairs, MOIETY_MAPPING_MISSING, allergy, component);
					case MOIETY_RELATED -> pair(pairs, MOIETY_MATCH_NOT_EVALUATED, allergy, component);
					case UNRELATED -> { }
				}
			}
		}

		List<UnavailableCheck> unavailable = new ArrayList<>();
		for (CheckCode code : CheckCode.values()) {
			if (ids.containsKey(code)) {
				unavailable.add(new UnavailableCheck(code, ids.get(code).stream().map(String::valueOf).toList(), List.of()));
			} else if (pairs.containsKey(code)) {
				unavailable.add(new UnavailableCheck(code, List.of(), pairs.get(code).stream()
						.map(p -> new Pair(String.valueOf(p[0]), String.valueOf(p[1]))).toList()));
			}
		}

		AssessmentStatus status = unavailable.isEmpty() ? AssessmentStatus.COMPLETE : AssessmentStatus.INCOMPLETE;
		NoMatch noMatch = null;
		if (status == AssessmentStatus.COMPLETE && warnings.isEmpty()) {
			noMatch = NoMatch.of(allergies.status() == AllergyListStatus.NONE_REPORTED
					? NoMatchBasis.NONE_REPORTED : NoMatchBasis.NO_MATCHING_INGREDIENT);
		}
		var scope = new CheckedScope(String.valueOf(product.datasetVersionId()), allergies.status(),
				checked.stream().map(r -> String.valueOf(r.ingredientId())).toList(),
				components.stream().map(ActiveAllergyRules::checkedComponent).toList(),
				ActiveAllergyAssessmentResponse.MATCH_BASIS, ActiveAllergyAssessmentResponse.NOT_CHECKED);
		var medication = new ActiveAllergyAssessmentResponse.Medication(String.valueOf(product.id()), product.name(),
				product.recordVerified() ? Verification.VERIFIED : Verification.UNVERIFIED);
		return new ActiveAllergyAssessmentResponse(status, null, medication, warnings, unavailable, scope, noMatch,
				AssessmentNotice.CURRENT);
	}

	private static Warning warning(AllergyReference allergy, Component component) {
		String id = String.valueOf(component.ingredientId());
		return new Warning(ActiveAllergyAssessmentResponse.RISK_TYPE, id, id, component.name(),
				ActiveAllergyAssessmentResponse.SAME_INGREDIENT, verification(component), allergy.retired(),
				component.source());
	}

	private static CheckedComponent checkedComponent(Component component) {
		var source = component.source();
		return new CheckedComponent(String.valueOf(component.ingredientId()), component.name(),
				verification(component), source == null ? null : source.sourceId());
	}

	private static Verification verification(Component component) {
		return component.verified() ? Verification.VERIFIED : Verification.UNVERIFIED;
	}

	private static void add(Map<CheckCode, TreeSet<Long>> ids, CheckCode code, long id) {
		ids.computeIfAbsent(code, k -> new TreeSet<>()).add(id);
	}

	private static void pair(Map<CheckCode, TreeSet<long[]>> pairs, CheckCode code, AllergyReference allergy,
			Component component) {
		// Order: component, then allergy, matching the warnings.
		pairs.computeIfAbsent(code, k -> new TreeSet<>(Comparator.<long[]>comparingLong(p -> p[1])
				.thenComparingLong(p -> p[0]))).add(new long[] { allergy.ingredientId(), component.ingredientId() });
	}

	private static void positive(long number) {
		if (number <= 0) {
			throw new IllegalArgumentException("id");
		}
	}
}
