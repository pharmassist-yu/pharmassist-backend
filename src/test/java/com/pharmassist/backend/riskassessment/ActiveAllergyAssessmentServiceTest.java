package com.pharmassist.backend.riskassessment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import com.pharmassist.backend.profile.ProfileAllergyReader;
import com.pharmassist.backend.profile.ProfileAllergyReader.ActiveAllergies;
import com.pharmassist.backend.profile.ProfileAllergyReader.ListStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AssessmentStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.CheckCode;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Reason;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Source;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.AllergyReference;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.Component;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.Product;

/** SCRUM-134 evaluation order with test doubles: each answering step stops all later data access. Synthetic ids. */
class ActiveAllergyAssessmentServiceTest {

	private final AssessmentCatalogRepository catalog = mock(AssessmentCatalogRepository.class);
	private final ProfileAllergyReader profile = mock(ProfileAllergyReader.class);
	private final ActiveAllergyAssessmentService service = new ActiveAllergyAssessmentService(catalog, profile);

	private static final Source KUB = new Source("31", "KÜB", "Sentetik", "https://example.invalid/kub", "2");

	@Test
	void notConfirmedTouchesNeitherCatalogNorProfile() {
		var response = service.assess(new ActiveAllergyAssessmentRequest(12, false));
		assertThat(response.assessmentStatus()).isEqualTo(AssessmentStatus.NOT_ASSESSED);
		assertThat(response.reason()).isEqualTo(Reason.NOT_CONFIRMED);
		verifyNoInteractions(catalog, profile);
	}

	@Test
	void unknownOrHiddenProductIsNotAssessedWithoutReadingTheProfile() {
		when(catalog.visibleProduct(12)).thenReturn(Optional.empty());
		var response = service.assess(new ActiveAllergyAssessmentRequest(12, true));
		assertThat(response).isEqualTo(ActiveAllergyAssessmentResponse.notAssessed(Reason.PRODUCT_NOT_AVAILABLE));
		verifyNoInteractions(profile);
		verify(catalog, never()).references(any());
	}

	@Test
	void catalogFailureBeforeTheProfileIsCatalogUnavailable() {
		when(catalog.visibleProduct(12)).thenThrow(new DataAccessResourceFailureException("down"));
		assertThat(service.assess(new ActiveAllergyAssessmentRequest(12, true)).reason())
				.isEqualTo(Reason.CATALOG_UNAVAILABLE);
		verifyNoInteractions(profile);
	}

	@Test
	void profileFailureIsProfileUnavailable() {
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(component(9, true))));
		when(profile.activeIngredientAllergies()).thenThrow(new ProfileAllergyReader.Unavailable());
		var response = service.assess(new ActiveAllergyAssessmentRequest(12, true));
		assertThat(response.assessmentStatus()).isEqualTo(AssessmentStatus.NOT_ASSESSED);
		assertThat(response.reason()).isEqualTo(Reason.PROFILE_UNAVAILABLE);
		assertThat(response.warnings()).isEmpty();
		verify(catalog, never()).references(any());
	}

	@Test
	void referenceLookupFailureIsCatalogUnavailable() {
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(component(9, true))));
		when(profile.activeIngredientAllergies()).thenReturn(new ActiveAllergies(ListStatus.PRESENT, Set.of(9L)));
		when(catalog.references(any())).thenThrow(new IllegalStateException("down"));
		assertThat(service.assess(new ActiveAllergyAssessmentRequest(12, true)).reason())
				.isEqualTo(Reason.CATALOG_UNAVAILABLE);
	}

	@Test
	void assessedResultUsesOnlyTheProfileIdsAndTheCatalog() {
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(component(8, true), component(9, true))));
		when(profile.activeIngredientAllergies()).thenReturn(new ActiveAllergies(ListStatus.PRESENT, Set.of(9L)));
		when(catalog.references(Set.of(9L))).thenReturn(Map.of(9L, new AllergyReference(9, 90L, null, false)));
		var response = service.assess(new ActiveAllergyAssessmentRequest(12, true));
		assertThat(response.assessmentStatus()).isEqualTo(AssessmentStatus.COMPLETE);
		assertThat(response.warnings()).extracting(w -> w.componentIngredientId()).containsExactly("9");
		assertThat(response.checkedScope().datasetVersionId()).isEqualTo("3");
		verify(profile).activeIngredientAllergies();
		verifyNoMoreInteractions(profile);
	}

	@Test
	void knownWarningSurvivesAnUnresolvedPairInACombinationProduct() {
		// Component 8 has no moiety mapping: the pair (9, 8) is unknown, but the exact match on 9 still warns.
		var unmapped = new Component(8, "sentetik-8", null, null, true, KUB);
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(unmapped, component(9, true))));
		when(profile.activeIngredientAllergies()).thenReturn(new ActiveAllergies(ListStatus.PRESENT, Set.of(9L)));
		when(catalog.references(Set.of(9L))).thenReturn(Map.of(9L, new AllergyReference(9, 90L, null, false)));
		var response = service.assess(new ActiveAllergyAssessmentRequest(12, true));
		assertThat(response.assessmentStatus()).isEqualTo(AssessmentStatus.INCOMPLETE);
		assertThat(response.warnings()).extracting(w -> w.componentIngredientId()).containsExactly("9");
		assertThat(response.unavailableChecks()).extracting(c -> c.code()).containsExactly(CheckCode.MOIETY_MAPPING_MISSING);
		assertThat(response.noMatch()).isNull();
	}

	@Test
	void notRecordedListSkipsTheReferenceLookupResultButStillAssesses() {
		when(catalog.visibleProduct(12)).thenReturn(Optional.of(product(component(9, true))));
		when(profile.activeIngredientAllergies()).thenReturn(new ActiveAllergies(ListStatus.NOT_RECORDED, Set.of()));
		when(catalog.references(Set.of())).thenReturn(Map.of());
		var response = service.assess(new ActiveAllergyAssessmentRequest(12, true));
		assertThat(response.assessmentStatus()).isEqualTo(AssessmentStatus.INCOMPLETE);
		assertThat(response.unavailableChecks()).extracting(c -> c.code()).containsExactly(CheckCode.ALLERGY_LIST_NOT_RECORDED);
	}

	private static Product product(Component... components) {
		return new Product(12, "Sentetik Ürün", 3, true, List.of(components));
	}

	private static Component component(long id, boolean verified) {
		return new Component(id, "sentetik-" + id, id * 10, null, verified, KUB);
	}
}
