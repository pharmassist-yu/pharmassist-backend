package com.pharmassist.backend.riskassessment;

import java.util.List;
import java.util.Objects;

/**
 * Wire projection of the SCRUM-134 active ingredient allergy assessment. Identifiers are decimal strings.
 *
 * <p>The constructor enforces the contract, so no inconsistent response can be built:
 * <ul>
 * <li>{@code NOT_ASSESSED} has a {@code reason} and nothing else: no medication, scope, warnings or checks.</li>
 * <li>An assessed result has a medication and a {@code checkedScope}; it is {@code COMPLETE} exactly when
 * {@code unavailableChecks} is empty.</li>
 * <li>{@code noMatch} is present exactly when the result is {@code COMPLETE} with no warnings.</li>
 * <li>A warning without a current KÜB source says so ({@code CURRENT_KUB_NOT_FOUND} and its fixed message), and
 * the result is then {@code INCOMPLETE} with {@code COMPONENT_SOURCE_MISSING} for that component: a missing
 * source never removes the warning and never shows it as source-confirmed.</li>
 * <li>{@code notice} is never null; the lists are never null.</li>
 * </ul>
 */
record ActiveAllergyAssessmentResponse(AssessmentStatus assessmentStatus, Reason reason, Medication medication,
		List<Warning> warnings, List<UnavailableCheck> unavailableChecks, CheckedScope checkedScope,
		NoMatch noMatch, AssessmentNotice notice) {

	static final String RISK_TYPE = "ACTIVE_INGREDIENT_ALLERGY";
	static final String SAME_INGREDIENT = "SAME_INGREDIENT";
	static final List<String> MATCH_BASIS = List.of(SAME_INGREDIENT);
	static final List<String> NOT_CHECKED = List.of("EXCIPIENTS", "INTERACTIONS", "EQUIVALENTS", "DOSE",
			"CROSS_REACTIVITY");

	enum AssessmentStatus { COMPLETE, INCOMPLETE, NOT_ASSESSED }

	enum Reason { NOT_CONFIRMED, PRODUCT_NOT_AVAILABLE, PROFILE_UNAVAILABLE, CATALOG_UNAVAILABLE }

	enum Verification { VERIFIED, UNVERIFIED }

	enum AllergyListStatus { NOT_RECORDED, NONE_REPORTED, PRESENT }

	/** Declaration order is the order on the wire. */
	enum CheckCode {
		PRODUCT_RECORD_NOT_VERIFIED, COMPONENT_NOT_VERIFIED, COMPONENT_SOURCE_MISSING, NO_COMPONENTS,
		ALLERGY_LIST_NOT_RECORDED, ALLERGY_REFERENCE_UNKNOWN, MOIETY_MAPPING_MISSING, MOIETY_MATCH_NOT_EVALUATED
	}

	enum NoMatchBasis {
		NO_MATCHING_INGREDIENT("Profilinizde kayıtlı etken madde alerjileri ile bu ürünün kontrol edilen etken "
				+ "maddeleri arasında aynı etken madde bulunmadı."),
		NONE_REPORTED("Profilinizde etken madde alerjisi bildirilmediği için bu ürün için etken madde alerjisi "
				+ "uyarısı oluşmadı.");

		final String message;
		NoMatchBasis(String message) { this.message = message; }
	}

	/**
	 * Whether the matched component is documented in a current KÜB. The wording is fixed per status; the
	 * not-found text says that the match was not confirmed by a source.
	 */
	enum SourceStatus {
		CURRENT_KUB("Bu ürün, profilinizde alerji olarak kayıtlı bir etken maddeyi içeriyor. Bu etken madde, ürünün "
				+ "güncel KÜB (Kısa Ürün Bilgisi) belgesinde yer alıyor."),
		CURRENT_KUB_NOT_FOUND("Bu ürün, katalog kaydına göre profilinizde alerji olarak kayıtlı bir etken maddeyi "
				+ "içeriyor. Bu etken madde için güncel KÜB (Kısa Ürün Bilgisi) kaynağı bulunamadı; eşleşme kaynakla "
				+ "doğrulanmadı ve değerlendirme eksik kaldı.");

		final String message;
		SourceStatus(String message) { this.message = message; }
	}

	ActiveAllergyAssessmentResponse {
		Objects.requireNonNull(assessmentStatus);
		Objects.requireNonNull(notice);
		warnings = List.copyOf(warnings);
		unavailableChecks = List.copyOf(unavailableChecks);
		if (assessmentStatus == AssessmentStatus.NOT_ASSESSED) {
			if (reason == null || medication != null || checkedScope != null || noMatch != null
					|| !warnings.isEmpty() || !unavailableChecks.isEmpty()) {
				throw new IllegalArgumentException("NOT_ASSESSED carries only a reason");
			}
		} else {
			if (reason != null || medication == null || checkedScope == null) {
				throw new IllegalArgumentException("an assessed result needs a medication and a scope");
			}
			if ((assessmentStatus == AssessmentStatus.COMPLETE) != unavailableChecks.isEmpty()) {
				throw new IllegalArgumentException("COMPLETE exactly when no check is unavailable");
			}
			boolean noMatchExpected = assessmentStatus == AssessmentStatus.COMPLETE && warnings.isEmpty();
			if (noMatchExpected != (noMatch != null)) {
				throw new IllegalArgumentException("noMatch only for COMPLETE without warnings");
			}
			if (noMatch != null && (noMatch.basis() == NoMatchBasis.NONE_REPORTED)
					!= (checkedScope.allergyListStatus() == AllergyListStatus.NONE_REPORTED)) {
				throw new IllegalArgumentException("noMatch basis must follow the allergy list");
			}
			List<String> missing = unavailableChecks.stream()
					.filter(check -> check.code() == CheckCode.COMPONENT_SOURCE_MISSING).findFirst()
					.map(UnavailableCheck::ingredientIds).orElse(List.of());
			for (Warning warning : warnings) {
				if (warning.sourceStatus() == SourceStatus.CURRENT_KUB_NOT_FOUND
						&& !missing.contains(warning.componentIngredientId())) {
					throw new IllegalArgumentException("an unsourced warning needs COMPONENT_SOURCE_MISSING");
				}
			}
		}
	}

	static ActiveAllergyAssessmentResponse notAssessed(Reason reason) {
		return new ActiveAllergyAssessmentResponse(AssessmentStatus.NOT_ASSESSED, Objects.requireNonNull(reason),
				null, List.of(), List.of(), null, null, AssessmentNotice.CURRENT);
	}

	@Override
	public String toString() {
		return "Assessment[redacted]";
	}

	record Medication(String id, String name, Verification catalogStatus) {
		Medication {
			Objects.requireNonNull(id);
			Objects.requireNonNull(catalogStatus);
		}
	}

	record Source(String sourceId, String documentType, String title, String url, String section) {
		Source { Objects.requireNonNull(sourceId); }
	}

	record Warning(String riskType, String allergyIngredientId, String componentIngredientId, String ingredientName,
			String matchBasis, Verification componentVerification, boolean allergyRetired, Source source,
			SourceStatus sourceStatus, String message) {
		Warning {
			Objects.requireNonNull(allergyIngredientId);
			Objects.requireNonNull(componentIngredientId);
			Objects.requireNonNull(componentVerification);
			Objects.requireNonNull(sourceStatus);
			if (!RISK_TYPE.equals(riskType) || !SAME_INGREDIENT.equals(matchBasis)
					|| !allergyIngredientId.equals(componentIngredientId)) {
				throw new IllegalArgumentException("only exact ingredient matches are warnings");
			}
			if ((source == null) != (sourceStatus == SourceStatus.CURRENT_KUB_NOT_FOUND)
					|| !sourceStatus.message.equals(message)) {
				throw new IllegalArgumentException("source status and message must follow the source");
			}
		}

		/** The wire form of a warning; status and wording follow {@code source}. */
		static Warning of(String ingredientId, String ingredientName, Verification componentVerification,
				boolean allergyRetired, Source source) {
			SourceStatus status = source == null ? SourceStatus.CURRENT_KUB_NOT_FOUND : SourceStatus.CURRENT_KUB;
			return new Warning(RISK_TYPE, ingredientId, ingredientId, ingredientName, SAME_INGREDIENT,
					componentVerification, allergyRetired, source, status, status.message);
		}
		@Override public String toString() { return "Warning[redacted]"; }
	}

	record Pair(String allergyIngredientId, String componentIngredientId) {
		Pair {
			Objects.requireNonNull(allergyIngredientId);
			Objects.requireNonNull(componentIngredientId);
		}
		@Override public String toString() { return "Pair[redacted]"; }
	}

	record UnavailableCheck(CheckCode code, List<String> ingredientIds, List<Pair> pairs) {
		UnavailableCheck {
			Objects.requireNonNull(code);
			ingredientIds = List.copyOf(ingredientIds);
			pairs = List.copyOf(pairs);
		}
		@Override public String toString() { return "UnavailableCheck[" + code + "]"; }
	}

	record CheckedComponent(String ingredientId, String name, Verification verification, String sourceId) {
		CheckedComponent {
			Objects.requireNonNull(ingredientId);
			Objects.requireNonNull(verification);
		}
	}

	record CheckedScope(String datasetVersionId, AllergyListStatus allergyListStatus,
			List<String> checkedAllergyIngredientIds, List<CheckedComponent> checkedComponents,
			List<String> matchBasis, List<String> notChecked) {
		CheckedScope {
			Objects.requireNonNull(datasetVersionId);
			Objects.requireNonNull(allergyListStatus);
			checkedAllergyIngredientIds = List.copyOf(checkedAllergyIngredientIds);
			checkedComponents = List.copyOf(checkedComponents);
			matchBasis = List.copyOf(matchBasis);
			notChecked = List.copyOf(notChecked);
		}
		@Override public String toString() { return "CheckedScope[redacted]"; }
	}

	record NoMatch(NoMatchBasis basis, String message) {
		NoMatch {
			Objects.requireNonNull(basis);
			if (!basis.message.equals(message)) {
				throw new IllegalArgumentException("noMatch message is fixed per basis");
			}
		}
		static NoMatch of(NoMatchBasis basis) { return new NoMatch(basis, basis.message); }
	}
}
