package com.pharmassist.backend.riskassessment;

import static com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.CheckCode.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AllergyListStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AssessmentStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.CheckCode;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.NoMatchBasis;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Pair;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Source;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.SourceStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.UnavailableCheck;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Verification;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.AllergyList;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.AllergyReference;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.Component;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.PairClass;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.Product;

/**
 * SCRUM-134 rule table over synthetic, abstract catalog ids. These are illustrations of the contract, not the
 * SCRUM-144 reference cases, which are still under independent review and are not encoded here.
 */
class ActiveAllergyRulesTest {

	// Abstract ingredient ids; moiety ids are ingredient ids too.
	private static final long A = 101, B = 102, C = 103, D = 104, M = 110, MA = 111, MB = 112, MD = 114, MM = 115;

	// ---- Pair classification ----

	@Test
	void exactIdentityIsAMatchWhateverTheMoietyData() {
		assertThat(ActiveAllergyRules.classify(allergy(A, null), component(A, null))).isEqualTo(PairClass.EXACT_MATCH);
		assertThat(ActiveAllergyRules.classify(allergy(A, MA), component(A, MB))).isEqualTo(PairClass.EXACT_MATCH);
	}

	@Test
	void anEmptyMoietyIsUnknownNeverAParentOrANonMatch() {
		assertThat(ActiveAllergyRules.classify(allergy(A, null), component(B, MB))).isEqualTo(PairClass.MAPPING_MISSING);
		assertThat(ActiveAllergyRules.classify(allergy(A, MA), component(B, null))).isEqualTo(PairClass.MAPPING_MISSING);
		assertThat(ActiveAllergyRules.classify(allergy(A, null), component(B, null))).isEqualTo(PairClass.MAPPING_MISSING);
	}

	@Test
	void aChainedMoietyIsNotASufficientMapping() {
		// B's moiety MB itself points to MM: only one-level mappings are trusted.
		assertThat(ActiveAllergyRules.classify(allergy(A, MA), component(B, MB, MM))).isEqualTo(PairClass.MAPPING_MISSING);
		assertThat(ActiveAllergyRules.classify(allergy(A, MA, MM), component(B, MB))).isEqualTo(PairClass.MAPPING_MISSING);
		// A self-referencing moiety record is a parent, so the mapping is one level.
		assertThat(ActiveAllergyRules.classify(allergy(A, MA, MA), component(B, MB, MB))).isEqualTo(PairClass.UNRELATED);
	}

	@Test
	void sameOrCrossReferencedMoietyIsRelatedButNotEvaluated() {
		assertThat(ActiveAllergyRules.classify(allergy(A, M), component(B, M))).isEqualTo(PairClass.MOIETY_RELATED);
		// The component's moiety is the allergy itself (allergy M is a self-referencing parent).
		assertThat(ActiveAllergyRules.classify(allergy(M, M, M), component(B, M))).isEqualTo(PairClass.MOIETY_RELATED);
		// The allergy's moiety is the component itself.
		assertThat(ActiveAllergyRules.classify(allergy(A, M), component(M, M, M))).isEqualTo(PairClass.MOIETY_RELATED);
	}

	@Test
	void differentKnownMoietiesAreUnrelated() {
		assertThat(ActiveAllergyRules.classify(allergy(A, MA), component(B, MB))).isEqualTo(PairClass.UNRELATED);
	}

	// ---- Contract examples Ö1–Ö9 (verified product, verified sourced components) ----

	@Test
	void o1DifferentKnownMoietiesGiveCompleteWithNoMatch() {
		var result = evaluate(present(A), refs(allergy(A, MA)), component(B, MB));
		assertComplete(result);
		assertThat(result.warnings()).isEmpty();
		assertThat(result.noMatch().basis()).isEqualTo(NoMatchBasis.NO_MATCHING_INGREDIENT);
	}

	@Test
	void o2OnlyExactPairsGiveCompleteWithAWarningEvenWithoutMoietyData() {
		var result = evaluate(present(A), refs(allergy(A, null)), component(A, null));
		assertComplete(result);
		assertThat(result.noMatch()).isNull();
		assertThat(result.warnings()).singleElement().satisfies(w -> {
			assertThat(w.riskType()).isEqualTo("ACTIVE_INGREDIENT_ALLERGY");
			assertThat(w.allergyIngredientId()).isEqualTo(String.valueOf(A));
			assertThat(w.componentIngredientId()).isEqualTo(String.valueOf(A));
			assertThat(w.matchBasis()).isEqualTo("SAME_INGREDIENT");
			assertThat(w.componentVerification()).isEqualTo(Verification.VERIFIED);
			assertThat(w.allergyRetired()).isFalse();
			assertThat(w.source()).isEqualTo(source(A));
			assertThat(w.sourceStatus()).isEqualTo(SourceStatus.CURRENT_KUB);
			assertThat(w.message()).isEqualTo(SourceStatus.CURRENT_KUB.message);
		});
	}

	/** PR #19 review: no current KÜB keeps the warning, says so, and is never a complete or confirmed match. */
	@Test
	void missingCurrentKubKeepsTheWarningSaysSoAndIsIncomplete() {
		// Everything else is known and verified, so the missing source is the only gap.
		var unsourced = new Component(A, "madde-a", null, null, true, null);
		var result = evaluate(present(A), refs(allergy(A, null)), unsourced);
		assertIncomplete(result);
		assertThat(codes(result)).containsExactly(COMPONENT_SOURCE_MISSING);
		assertThat(ids(result, COMPONENT_SOURCE_MISSING)).containsExactly(String.valueOf(A));
		assertThat(result.noMatch()).isNull();
		assertThat(result.warnings()).singleElement().satisfies(w -> {
			assertThat(w.componentIngredientId()).isEqualTo(String.valueOf(A));
			assertThat(w.source()).isNull();
			assertThat(w.sourceStatus()).isEqualTo(SourceStatus.CURRENT_KUB_NOT_FOUND);
			assertThat(w.message()).isEqualTo(SourceStatus.CURRENT_KUB_NOT_FOUND.message)
					.contains("güncel KÜB", "kaynağı bulunamadı", "kaynakla doğrulanmadı");
		});
		assertThat(result.checkedScope().checkedComponents().getFirst().sourceId()).isNull();

		// The same product with its current KÜB: unchanged, complete and source-confirmed.
		var sourced = evaluate(present(A), refs(allergy(A, null)), component(A, null));
		assertComplete(sourced);
		assertThat(sourced.warnings()).singleElement().satisfies(w -> {
			assertThat(w.source()).isEqualTo(source(A));
			assertThat(w.sourceStatus()).isEqualTo(SourceStatus.CURRENT_KUB);
		});
	}

	@Test
	void o3OneUnknownPairMakesTheResultIncompleteButKeepsTheExactWarning() {
		var result = evaluate(present(A, C), refs(allergy(A, null), allergy(C, null)), component(A, null));
		assertIncomplete(result);
		assertThat(result.warnings()).extracting(w -> w.allergyIngredientId()).containsExactly(String.valueOf(A));
		assertThat(codes(result)).containsExactly(MOIETY_MAPPING_MISSING);
		assertThat(pairs(result, MOIETY_MAPPING_MISSING)).containsExactly(pair(C, A));
	}

	@Test
	void o4MissingMappingGivesNeitherWarningNorNoMatch() {
		var result = evaluate(present(A), refs(allergy(A, null)), component(B, MB));
		assertIncomplete(result);
		assertThat(result.warnings()).isEmpty();
		assertThat(pairs(result, MOIETY_MAPPING_MISSING)).containsExactly(pair(A, B));
	}

	@Test
	void o5SameMoietyIsNotEvaluatedAndNeverComplete() {
		var result = evaluate(present(A), refs(allergy(A, M)), component(B, M));
		assertIncomplete(result);
		assertThat(result.warnings()).isEmpty();
		assertThat(codes(result)).containsExactly(MOIETY_MATCH_NOT_EVALUATED);
		assertThat(pairs(result, MOIETY_MATCH_NOT_EVALUATED)).containsExactly(pair(A, B));
	}

	@Test
	void o6ComponentPointingToTheAllergyAsItsMoiety() {
		// Self-referencing parent: related, not evaluated.
		var related = evaluate(present(M), refs(allergy(M, M, M)), component(B, M));
		assertThat(codes(related)).containsExactly(MOIETY_MATCH_NOT_EVALUATED);
		// If the allergy record itself points further (M -> MM), B's mapping is a chain: unknown.
		var chained = evaluate(present(M), refs(allergy(M, MM)), component(B, M, MM));
		assertThat(codes(chained)).containsExactly(MOIETY_MAPPING_MISSING);
		assertIncomplete(related);
		assertIncomplete(chained);
	}

	@Test
	void o7CombinationProductWarnsOnTheMatchingComponentAndIsComplete() {
		var result = evaluate(present(D), refs(allergy(D, MD)), component(B, MB), component(D, MD));
		assertComplete(result);
		assertThat(result.warnings()).extracting(w -> w.componentIngredientId()).containsExactly(String.valueOf(D));
		assertThat(result.checkedScope().checkedComponents()).extracting(c -> c.ingredientId())
				.containsExactly(String.valueOf(B), String.valueOf(D));
	}

	@Test
	void o8RetiredAllergyIsStillMatched() {
		var result = evaluate(present(A), Map.of(A, new AllergyReference(A, MA, null, true)), component(A, MA));
		assertComplete(result);
		assertThat(result.warnings()).singleElement().satisfies(w -> assertThat(w.allergyRetired()).isTrue());
	}

	@Test
	void o9NoneReportedIsCompleteWithItsOwnNoMatchWording() {
		var result = evaluate(new AllergyList(AllergyListStatus.NONE_REPORTED, Set.of()), Map.of(), component(B, null));
		assertComplete(result);
		assertThat(result.noMatch().basis()).isEqualTo(NoMatchBasis.NONE_REPORTED);
		assertThat(result.checkedScope().allergyListStatus()).isEqualTo(AllergyListStatus.NONE_REPORTED);
		assertThat(result.checkedScope().checkedAllergyIngredientIds()).isEmpty();
	}

	// ---- Every pair decides completeness ----

	@Test
	void manyUnrelatedPairsAndASingleUnknownPairIsIncomplete() {
		var allergies = present(A, B, C, D);
		var references = refs(allergy(A, MA), allergy(B, MB), allergy(C, null), allergy(D, MD));
		var result = evaluate(allergies, references, component(M, M, M), component(MM, MM, MM));
		assertIncomplete(result);
		assertThat(result.noMatch()).isNull();
		assertThat(pairs(result, MOIETY_MAPPING_MISSING)).containsExactly(pair(C, M), pair(C, MM));
		// The same profile without C is complete.
		var without = evaluate(present(A, B, D), refs(allergy(A, MA), allergy(B, MB), allergy(D, MD)),
				component(M, M, M), component(MM, MM, MM));
		assertComplete(without);
	}

	@Test
	void aSingleRelatedPairAmongManyIsIncomplete() {
		var result = evaluate(present(A, B), refs(allergy(A, MA), allergy(B, M)), component(C, M), component(D, MD));
		assertIncomplete(result);
		assertThat(pairs(result, MOIETY_MATCH_NOT_EVALUATED)).containsExactly(pair(B, C));
		assertThat(result.warnings()).isEmpty();
	}

	// ---- Product, component and list checks ----

	@Test
	void unverifiedProductRecordDoesNotSuppressAnExactWarning() {
		var product = new Product(12, "Ürün", 3, false, List.of(component(A, MA)));
		var result = ActiveAllergyRules.evaluate(product, present(A), refs(allergy(A, MA)));
		assertIncomplete(result);
		assertThat(codes(result)).containsExactly(PRODUCT_RECORD_NOT_VERIFIED);
		assertThat(result.medication().catalogStatus()).isEqualTo(Verification.UNVERIFIED);
		assertThat(result.warnings()).hasSize(1);
	}

	@Test
	void unverifiedOrUnsourcedComponentsAreReportedAndStillWarn() {
		var unverified = new Component(A, "madde-a", MA, null, false, source(A));
		var unsourced = new Component(B, "madde-b", MB, null, true, null);
		var result = evaluate(present(A, B), refs(allergy(A, MA), allergy(B, MB)), unverified, unsourced);
		assertIncomplete(result);
		assertThat(codes(result)).containsExactly(COMPONENT_NOT_VERIFIED, COMPONENT_SOURCE_MISSING);
		assertThat(ids(result, COMPONENT_NOT_VERIFIED)).containsExactly(String.valueOf(A));
		assertThat(ids(result, COMPONENT_SOURCE_MISSING)).containsExactly(String.valueOf(B));
		assertThat(result.warnings()).hasSize(2);
		assertThat(result.warnings().get(0).componentVerification()).isEqualTo(Verification.UNVERIFIED);
		assertThat(result.warnings().get(1).source()).isNull();
		assertThat(result.warnings().get(0).sourceStatus()).isEqualTo(SourceStatus.CURRENT_KUB);
		assertThat(result.warnings().get(1).sourceStatus()).isEqualTo(SourceStatus.CURRENT_KUB_NOT_FOUND);
		assertThat(result.checkedScope().checkedComponents().get(1).sourceId()).isNull();
	}

	@Test
	void productWithoutComponentsIsIncomplete() {
		var result = evaluate(new AllergyList(AllergyListStatus.NONE_REPORTED, Set.of()), Map.of());
		assertIncomplete(result);
		assertThat(codes(result)).containsExactly(NO_COMPONENTS);
		assertThat(result.checkedScope().checkedComponents()).isEmpty();
	}

	@Test
	void notRecordedListIsIncompleteWithoutPairs() {
		var result = evaluate(new AllergyList(AllergyListStatus.NOT_RECORDED, Set.of()), Map.of(), component(A, MA));
		assertIncomplete(result);
		assertThat(codes(result)).containsExactly(ALLERGY_LIST_NOT_RECORDED);
		assertThat(result.warnings()).isEmpty();
	}

	@Test
	void unknownAllergyIdsAreReportedAndFormNoPairs() {
		var result = evaluate(present(A, C), refs(allergy(A, MA)), component(B, MB));
		assertIncomplete(result);
		assertThat(codes(result)).containsExactly(ALLERGY_REFERENCE_UNKNOWN);
		assertThat(ids(result, ALLERGY_REFERENCE_UNKNOWN)).containsExactly(String.valueOf(C));
		assertThat(result.checkedScope().checkedAllergyIngredientIds()).containsExactly(String.valueOf(A));
	}

	@Test
	void checksAppearOnceInContractOrder() {
		var product = new Product(12, "Ürün", 3, false, List.of(new Component(B, "b", null, null, false, null),
				new Component(A, "a", null, null, false, null)));
		var result = ActiveAllergyRules.evaluate(product, present(C, D), refs(allergy(D, null)));
		assertThat(codes(result)).containsExactly(PRODUCT_RECORD_NOT_VERIFIED, COMPONENT_NOT_VERIFIED,
				COMPONENT_SOURCE_MISSING, ALLERGY_REFERENCE_UNKNOWN, MOIETY_MAPPING_MISSING);
		assertThat(ids(result, COMPONENT_NOT_VERIFIED)).containsExactly(String.valueOf(A), String.valueOf(B));
		assertThat(pairs(result, MOIETY_MAPPING_MISSING)).containsExactly(pair(D, A), pair(D, B));
		for (UnavailableCheck check : result.unavailableChecks()) {
			assertThat(check.ingredientIds().isEmpty() || check.pairs().isEmpty()).isTrue();
		}
	}

	// ---- Scope and determinism ----

	@Test
	void scopeRecordsTheCatalogVersionAndWhatWasNotChecked() {
		var result = evaluate(present(A), refs(allergy(A, MA)), component(B, MB));
		var scope = result.checkedScope();
		assertThat(scope.datasetVersionId()).isEqualTo("3");
		assertThat(scope.matchBasis()).containsExactly("SAME_INGREDIENT");
		assertThat(scope.notChecked()).containsExactly("EXCIPIENTS", "INTERACTIONS", "EQUIVALENTS", "DOSE",
				"CROSS_REACTIVITY");
		assertThat(result.medication().id()).isEqualTo("12");
		assertThat(result.notice()).isSameAs(AssessmentNotice.CURRENT);
	}

	@Test
	void outputDoesNotDependOnInputOrder() {
		var forward = evaluate(present(A, B, C), refs(allergy(A, null), allergy(B, null), allergy(C, MA)),
				component(A, null), component(B, null), component(D, MD));
		var reverse = ActiveAllergyRules.evaluate(new Product(12, "Ürün", 3, true,
				List.of(component(D, MD), component(B, null), component(A, null))), present(C, B, A),
				new HashMap<>(refs(allergy(C, MA), allergy(B, null), allergy(A, null))));
		assertThat(reverse).isEqualTo(forward);
		assertThat(forward.warnings()).extracting(w -> w.componentIngredientId())
				.containsExactly(String.valueOf(A), String.valueOf(B));
		assertThat(pairs(forward, MOIETY_MAPPING_MISSING)).containsExactly(pair(B, A), pair(C, A), pair(A, B),
				pair(C, B), pair(A, D), pair(B, D));
	}

	@Test
	void invalidInputsAreRejected() {
		assertThatThrownBy(() -> new AllergyList(AllergyListStatus.PRESENT, Set.of()))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new AllergyList(AllergyListStatus.NONE_REPORTED, Set.of(A)))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new Product(12, "Ürün", 3, true, List.of(component(A, MA), component(A, MA))))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> ActiveAllergyRules.evaluate(product(component(A, MA)), present(A),
				Map.of(A, allergy(B, MB)))).isInstanceOf(IllegalArgumentException.class);
		assertThat(present(A).toString()).doesNotContain(String.valueOf(A));
	}

	// ---- Helpers ----

	private static ActiveAllergyAssessmentResponse evaluate(AllergyList allergies, Map<Long, AllergyReference> refs,
			Component... components) {
		return ActiveAllergyRules.evaluate(product(components), allergies, refs);
	}

	private static Product product(Component... components) {
		return new Product(12, "Ürün", 3, true, List.of(components));
	}

	private static Component component(long id, Long moiety) {
		return component(id, moiety, null);
	}

	private static Component component(long id, Long moiety, Long moietyOfMoiety) {
		return new Component(id, "madde-" + id, moiety, moietyOfMoiety, true, source(id));
	}

	private static Source source(long id) {
		return new Source(String.valueOf(1000 + id), "KÜB", "KÜB " + id, "https://example.invalid/kub/" + id, "2");
	}

	private static AllergyReference allergy(long id, Long moiety) {
		return allergy(id, moiety, null);
	}

	private static AllergyReference allergy(long id, Long moiety, Long moietyOfMoiety) {
		return new AllergyReference(id, moiety, moietyOfMoiety, false);
	}

	private static Map<Long, AllergyReference> refs(AllergyReference... references) {
		return Arrays.stream(references).collect(Collectors.toMap(AllergyReference::ingredientId, r -> r));
	}

	private static AllergyList present(long... ids) {
		return new AllergyList(AllergyListStatus.PRESENT, Arrays.stream(ids).boxed().collect(Collectors.toSet()));
	}

	private static Pair pair(long allergy, long component) {
		return new Pair(String.valueOf(allergy), String.valueOf(component));
	}

	private static List<CheckCode> codes(ActiveAllergyAssessmentResponse result) {
		return result.unavailableChecks().stream().map(UnavailableCheck::code).toList();
	}

	private static List<String> ids(ActiveAllergyAssessmentResponse result, CheckCode code) {
		return check(result, code).ingredientIds();
	}

	private static List<Pair> pairs(ActiveAllergyAssessmentResponse result, CheckCode code) {
		return check(result, code).pairs();
	}

	private static UnavailableCheck check(ActiveAllergyAssessmentResponse result, CheckCode code) {
		return result.unavailableChecks().stream().filter(c -> c.code() == code).findFirst().orElseThrow();
	}

	private static void assertComplete(ActiveAllergyAssessmentResponse result) {
		assertThat(result.assessmentStatus()).isEqualTo(AssessmentStatus.COMPLETE);
		assertThat(result.unavailableChecks()).isEmpty();
	}

	private static void assertIncomplete(ActiveAllergyAssessmentResponse result) {
		assertThat(result.assessmentStatus()).isEqualTo(AssessmentStatus.INCOMPLETE);
		assertThat(result.unavailableChecks()).isNotEmpty();
		assertThat(result.noMatch()).isNull();
	}
}
