package com.pharmassist.backend.riskassessment;

import java.util.Map;
import java.util.Optional;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.stereotype.Service;

import com.pharmassist.backend.profile.ProfileAllergyReader;
import com.pharmassist.backend.profile.ProfileAllergyReader.ActiveAllergies;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AllergyListStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Reason;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.AllergyList;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.AllergyReference;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.Product;

/**
 * SCRUM-134 evaluation order; each step that answers ends the request:
 * <ol>
 * <li>{@code confirmed=false}: {@code NOT_CONFIRMED}. No catalog query, profile read or decryption.</li>
 * <li>Catalog product, visible under SCRUM-112: otherwise {@code PRODUCT_NOT_AVAILABLE}, without reading the
 * profile. Unknown and hidden products give the same answer.</li>
 * <li>The session owner's active ingredient allergy list only.</li>
 * <li>Catalog entries of the listed ids, then the pure {@link ActiveAllergyRules}.</li>
 * </ol>
 * Catalog and profile failures answer {@code NOT_ASSESSED} with a fixed reason; no cause is passed on.
 * A catalog failure logs only the failing step and the exception's class name: never the exception, its message,
 * the account, the product or any allergy id ({@link ProfileAllergyReader} does the same for the profile).
 * There is deliberately no enclosing transaction: each source reads in its own, so a failed profile read never
 * marks a catalog transaction rollback-only.
 */
@Service
class ActiveAllergyAssessmentService {

	private static final Log log = LogFactory.getLog(ActiveAllergyAssessmentService.class);

	private final AssessmentCatalogRepository catalog;
	private final ProfileAllergyReader profile;

	ActiveAllergyAssessmentService(AssessmentCatalogRepository catalog, ProfileAllergyReader profile) {
		this.catalog = catalog;
		this.profile = profile;
	}

	ActiveAllergyAssessmentResponse assess(ActiveAllergyAssessmentRequest request) {
		if (!request.confirmed()) {
			return ActiveAllergyAssessmentResponse.notAssessed(Reason.NOT_CONFIRMED);
		}
		Optional<Product> product;
		try {
			product = catalog.visibleProduct(request.medicationId());
		}
		catch (RuntimeException failure) {
			unavailable("product", failure);
			return ActiveAllergyAssessmentResponse.notAssessed(Reason.CATALOG_UNAVAILABLE);
		}
		if (product.isEmpty()) {
			return ActiveAllergyAssessmentResponse.notAssessed(Reason.PRODUCT_NOT_AVAILABLE);
		}
		ActiveAllergies allergies;
		try {
			allergies = profile.activeIngredientAllergies();
		}
		catch (RuntimeException failure) {
			return ActiveAllergyAssessmentResponse.notAssessed(Reason.PROFILE_UNAVAILABLE);
		}
		Map<Long, AllergyReference> references;
		try {
			references = catalog.references(allergies.ingredientIds());
		}
		catch (RuntimeException failure) {
			unavailable("references", failure);
			return ActiveAllergyAssessmentResponse.notAssessed(Reason.CATALOG_UNAVAILABLE);
		}
		var list = new AllergyList(AllergyListStatus.valueOf(allergies.status().name()), allergies.ingredientIds());
		return ActiveAllergyRules.evaluate(product.get(), list, references);
	}

	/** Class name only: messages of storage exceptions can carry SQL, hosts or values. */
	private static void unavailable(String step, RuntimeException failure) {
		log.warn("Risk assessment catalog unavailable (" + step + "): " + failure.getClass().getSimpleName());
	}
}
