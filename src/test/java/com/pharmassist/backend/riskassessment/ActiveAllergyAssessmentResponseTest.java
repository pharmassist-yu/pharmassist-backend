package com.pharmassist.backend.riskassessment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AllergyListStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AssessmentStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.CheckCode;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.CheckedScope;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Medication;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.NoMatch;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.NoMatchBasis;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Reason;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.UnavailableCheck;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Verification;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Warning;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** SCRUM-134: the response type cannot express a result the contract forbids. */
class ActiveAllergyAssessmentResponseTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final Medication MEDICATION = new Medication("12", "Ürün", Verification.VERIFIED);
	private static final UnavailableCheck CHECK = new UnavailableCheck(CheckCode.NO_COMPONENTS, List.of(), List.of());
	private static final Warning WARNING = new Warning("ACTIVE_INGREDIENT_ALLERGY", "9", "9", "madde",
			"SAME_INGREDIENT", Verification.VERIFIED, false, null);

	@ParameterizedTest
	@EnumSource(Reason.class)
	void notAssessedCarriesOnlyTheReasonAndTheNotice(Reason reason) throws Exception {
		var response = ActiveAllergyAssessmentResponse.notAssessed(reason);
		JsonNode json = JSON.readTree(JSON.writeValueAsString(response));
		assertThat(json.propertyNames()).containsExactly("assessmentStatus", "reason", "medication", "warnings",
				"unavailableChecks", "checkedScope", "noMatch", "notice");
		assertThat(json.get("assessmentStatus").asString()).isEqualTo("NOT_ASSESSED");
		assertThat(json.get("reason").asString()).isEqualTo(reason.name());
		assertThat(json.get("medication").isNull()).isTrue();
		assertThat(json.get("checkedScope").isNull()).isTrue();
		assertThat(json.get("noMatch").isNull()).isTrue();
		assertThat(json.get("warnings").isArray()).isTrue();
		assertThat(json.get("warnings")).isEmpty();
		assertThat(json.get("unavailableChecks")).isEmpty();
		assertNotice(json.get("notice"));
	}

	@Test
	void noticeIsMarkedAsAnUnapprovedDraft() {
		assertThat(AssessmentNotice.CURRENT.code()).isEqualTo("INFORMATIONAL_USE_ONLY");
		assertThat(AssessmentNotice.CURRENT.approved()).isFalse();
		assertThat(AssessmentNotice.CURRENT.version()).isEqualTo("draft-1");
		assertThat(AssessmentNotice.CURRENT.text()).contains("tıbbi kararın", "yerine geçmez", "112");
		assertThatThrownBy(() -> new AssessmentNotice("INFORMATIONAL_USE_ONLY", "v", false, " "))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void noticeIsRequired() {
		assertThatThrownBy(() -> new ActiveAllergyAssessmentResponse(AssessmentStatus.NOT_ASSESSED,
				Reason.NOT_CONFIRMED, null, List.of(), List.of(), null, null, null))
				.isInstanceOf(NullPointerException.class);
	}

	@Test
	void notAssessedRejectsAnyAssessmentContent() {
		assertInvalid(AssessmentStatus.NOT_ASSESSED, null, null, List.of(), List.of(), null, null);
		assertInvalid(AssessmentStatus.NOT_ASSESSED, Reason.NOT_CONFIRMED, MEDICATION, List.of(), List.of(), null, null);
		assertInvalid(AssessmentStatus.NOT_ASSESSED, Reason.NOT_CONFIRMED, null, List.of(WARNING), List.of(), null, null);
		assertInvalid(AssessmentStatus.NOT_ASSESSED, Reason.NOT_CONFIRMED, null, List.of(), List.of(CHECK), null, null);
		assertInvalid(AssessmentStatus.NOT_ASSESSED, Reason.NOT_CONFIRMED, null, List.of(), List.of(),
				scope(AllergyListStatus.PRESENT), null);
	}

	@Test
	void assessedResultsNeedMedicationAndScopeAndNoReason() {
		var scope = scope(AllergyListStatus.PRESENT);
		assertInvalid(AssessmentStatus.INCOMPLETE, Reason.NOT_CONFIRMED, MEDICATION, List.of(), List.of(CHECK), scope, null);
		assertInvalid(AssessmentStatus.INCOMPLETE, null, null, List.of(), List.of(CHECK), scope, null);
		assertInvalid(AssessmentStatus.INCOMPLETE, null, MEDICATION, List.of(), List.of(CHECK), null, null);
	}

	@Test
	void completeExactlyWhenNoCheckIsUnavailable() {
		var scope = scope(AllergyListStatus.PRESENT);
		assertInvalid(AssessmentStatus.COMPLETE, null, MEDICATION, List.of(WARNING), List.of(CHECK), scope, null);
		assertInvalid(AssessmentStatus.INCOMPLETE, null, MEDICATION, List.of(WARNING), List.of(), scope, null);
	}

	@Test
	void noMatchOnlyForCompleteWithoutWarnings() {
		var scope = scope(AllergyListStatus.PRESENT);
		var noMatch = NoMatch.of(NoMatchBasis.NO_MATCHING_INGREDIENT);
		assertInvalid(AssessmentStatus.COMPLETE, null, MEDICATION, List.of(), List.of(), scope, null);
		assertInvalid(AssessmentStatus.COMPLETE, null, MEDICATION, List.of(WARNING), List.of(), scope, noMatch);
		assertInvalid(AssessmentStatus.INCOMPLETE, null, MEDICATION, List.of(), List.of(CHECK), scope, noMatch);
		assertInvalid(AssessmentStatus.COMPLETE, null, MEDICATION, List.of(), List.of(), scope,
				NoMatch.of(NoMatchBasis.NONE_REPORTED));
		assertInvalid(AssessmentStatus.COMPLETE, null, MEDICATION, List.of(), List.of(),
				scope(AllergyListStatus.NONE_REPORTED), noMatch);
		assertThatThrownBy(() -> new NoMatch(NoMatchBasis.NO_MATCHING_INGREDIENT, "Ürün güvenlidir."))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void warningsAreOnlyExactIngredientMatches() {
		assertThatThrownBy(() -> new Warning("ACTIVE_INGREDIENT_ALLERGY", "9", "10", "madde", "SAME_INGREDIENT",
				Verification.VERIFIED, false, null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new Warning("ACTIVE_INGREDIENT_ALLERGY", "9", "9", "madde", "SAME_MOIETY",
				Verification.VERIFIED, false, null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new Warning("INTERACTION", "9", "9", "madde", "SAME_INGREDIENT",
				Verification.VERIFIED, false, null)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void assessedJsonCarriesTheDatasetVersionInTheScopeOnly() throws Exception {
		var response = new ActiveAllergyAssessmentResponse(AssessmentStatus.COMPLETE, null, MEDICATION, List.of(),
				List.of(), scope(AllergyListStatus.PRESENT), NoMatch.of(NoMatchBasis.NO_MATCHING_INGREDIENT),
				AssessmentNotice.CURRENT);
		JsonNode json = JSON.readTree(JSON.writeValueAsString(response));
		assertThat(json.get("medication").propertyNames()).containsExactly("id", "name", "catalogStatus");
		assertThat(json.get("medication").get("id").isString()).isTrue();
		assertThat(json.get("checkedScope").propertyNames()).containsExactly("datasetVersionId", "allergyListStatus",
				"checkedAllergyIngredientIds", "checkedComponents", "matchBasis", "notChecked");
		assertThat(json.get("checkedScope").get("datasetVersionId").asString()).isEqualTo("3");
		assertThat(json.get("checkedScope").get("notChecked").toString())
				.isEqualTo("[\"EXCIPIENTS\",\"INTERACTIONS\",\"EQUIVALENTS\",\"DOSE\",\"CROSS_REACTIVITY\"]");
		assertThat(json.get("noMatch").propertyNames()).containsExactly("basis", "message");
		assertNotice(json.get("notice"));
		assertThat(response.toString()).doesNotContain("12", "Ürün");
	}

	private static void assertNotice(JsonNode notice) {
		assertThat(notice.propertyNames()).containsExactly("code", "version", "approved", "text");
		assertThat(notice.get("code").asString()).isEqualTo("INFORMATIONAL_USE_ONLY");
		assertThat(notice.get("approved").asBoolean()).isFalse();
		assertThat(notice.get("text").asString()).isEqualTo(AssessmentNotice.CURRENT.text());
	}

	private static CheckedScope scope(AllergyListStatus status) {
		return new CheckedScope("3", status, List.of(), List.of(), ActiveAllergyAssessmentResponse.MATCH_BASIS,
				ActiveAllergyAssessmentResponse.NOT_CHECKED);
	}

	private static void assertInvalid(AssessmentStatus status, Reason reason, Medication medication,
			List<Warning> warnings, List<UnavailableCheck> checks, CheckedScope scope, NoMatch noMatch) {
		assertThatThrownBy(() -> new ActiveAllergyAssessmentResponse(status, reason, medication, warnings, checks,
				scope, noMatch, AssessmentNotice.CURRENT)).isInstanceOf(IllegalArgumentException.class);
	}
}
