package com.pharmassist.backend.riskassessment;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Statement;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import com.pharmassist.backend.profile.ProfileTestAccess;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AssessmentStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.CheckCode;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.NoMatchBasis;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Reason;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.SourceStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Verification;

/**
 * SCRUM-134 against the verified disposable MySQL fixture: real SCRUM-111/112 catalog rules, real encrypted
 * profile storage. Every product, ingredient, document and account is synthetic and created in this test's
 * rolled-back transaction. These are technical regression cases, not the SCRUM-144 reference cases.
 */
@com.pharmassist.backend.testsupport.IsolatedDatabaseTest
@Transactional
class ActiveAllergyAssessmentIntegrationTest {

	@Autowired JdbcTemplate jdbc;
	@Autowired PlatformTransactionManager manager;
	@Autowired AssessmentCatalogRepository catalog;

	private final String token = UUID.randomUUID().toString().substring(0, 8);
	private long form;
	private long unit;
	private long dataset;
	private long kub;
	private ProfileTestAccess storage;
	private long patient;
	private long other;

	@BeforeEach
	void setup() {
		form = insert("INSERT INTO pharmaceutical_form(code,name_tr) VALUES (?, 'Sentetik form')", "f" + token);
		unit = insert("INSERT INTO unit(code,dimension,factor_to_base) VALUES (?, 'MASS', 1)", "u" + token);
		dataset = insert("INSERT INTO dataset_version(version_label) VALUES (?)", "v" + token);
		kub = source("SMPC_KUB");
		var accounts = new long[2];
		storage = ProfileTestAccess.storage(jdbc, manager, id -> id == accounts[0] || id == accounts[1]);
		patient = storage.account();
		other = storage.account();
		accounts[0] = patient;
		accounts[1] = other;
		ProfileTestAccess.login(patient, "ROLE_PATIENT");
	}

	@AfterEach
	void clear() {
		SecurityContextHolder.clearContext();
	}

	// ---- Catalog repository ----

	@Test
	void reviewedProductIsVisibleWithVerifiedSourcedComponents() {
		long a = ingredient(null);
		long product = product("VERIFIED", a);
		approve(product, "record", "active_ingredients");
		var found = catalog.visibleProduct(product).orElseThrow();
		assertThat(found.recordVerified()).isTrue();
		assertThat(found.datasetVersionId()).isEqualTo(dataset);
		assertThat(found.components()).singleElement().satisfies(c -> {
			assertThat(c.ingredientId()).isEqualTo(a);
			assertThat(c.verified()).isTrue();
			assertThat(c.source().sourceId()).isEqualTo(Long.toString(kub));
			assertThat(c.source().documentType()).isEqualTo("KÜB");
			assertThat(c.source().section()).isEqualTo("2");
		});
	}

	@Test
	void unknownAndUnapprovedProductsAreNotVisible() {
		assertThat(catalog.visibleProduct(Long.MAX_VALUE)).isEmpty();
		long product = product("VERIFIED", ingredient(null));
		assertThat(catalog.visibleProduct(product)).isEmpty();
		approve(product, "record");
		assertThat(catalog.visibleProduct(product)).isPresent();
		jdbc.update("UPDATE medication_product SET validation_status='WITHDRAWN' WHERE medication_id=?", product);
		assertThat(catalog.visibleProduct(product)).isEmpty();
	}

	@Test
	void componentWithoutIngredientApprovalIsUnverified() {
		long product = product("VERIFIED", ingredient(null));
		approve(product, "record");
		assertThat(catalog.visibleProduct(product).orElseThrow().components().getFirst().verified()).isFalse();
	}

	@Test
	void visibleDraftIsNotARecordVerifiedProduct() {
		long product = product("DRAFT", ingredient(null));
		jdbc.update("UPDATE medication_product SET name_status='VERIFIED', form_status='VERIFIED' WHERE medication_id=?",
				product);
		approve(product, "product_name", "pharmaceutical_form", "active_ingredients");
		var found = catalog.visibleProduct(product).orElseThrow();
		assertThat(found.recordVerified()).isFalse();
		assertThat(found.components().getFirst().verified()).isTrue();
	}

	@Test
	void supersededOrPatientLeafletSourcesDoNotCount() {
		long a = ingredient(null);
		long b = ingredient(null);
		long leaflet = source("PIL_KT");
		long old = source("SMPC_KUB");
		long product = product("VERIFIED");
		link(product, leaflet);
		link(product, old);
		component(product, a, leaflet);
		component(product, b, old);
		jdbc.update("UPDATE source_document SET superseded_by_source_id=? WHERE source_id=?", kub, old);
		approve(product, "record", "active_ingredients");
		var components = catalog.visibleProduct(product).orElseThrow().components();
		assertThat(components).allSatisfy(c -> assertThat(c.source()).isNull());
	}

	@Test
	void referencesCarryMoietyChainAndRetirementAndOmitUnknownIds() {
		long parent = ingredient(null);
		long salt = ingredient(parent);
		long chained = ingredient(salt);
		long retired = ingredient(null);
		jdbc.update("INSERT INTO active_ingredient_retirement (ingredient_id,dataset_version_id) VALUES (?,?)", retired,
				dataset);
		var references = catalog.references(Set.of(parent, salt, chained, retired, Long.MAX_VALUE));
		assertThat(references).containsOnlyKeys(parent, salt, chained, retired);
		assertThat(references.get(parent).moietyId()).isNull();
		assertThat(references.get(salt).moietyId()).isEqualTo(parent);
		assertThat(references.get(salt).moietyOfMoietyId()).isNull();
		assertThat(references.get(chained).moietyOfMoietyId()).isEqualTo(parent);
		assertThat(references.get(retired).retired()).isTrue();
		assertThat(references.get(parent).retired()).isFalse();
		assertThat(catalog.references(Set.of())).isEmpty();
	}

	// ---- End to end: encrypted profile, real catalog, service ----

	@Test
	void combinationProductWarnsOnTheMatchingComponentFromTheEncryptedProfile() {
		long mA = ingredient(null);
		long mB = ingredient(null);
		long first = ingredient(mA);
		long second = ingredient(mB);
		long product = product("VERIFIED", first, second);
		approve(product, "record", "active_ingredients");
		mapToSelf(mA, mB);
		storage.activeAllergies(second);
		var response = service().assess(new ActiveAllergyAssessmentRequest(product, true));
		assertThat(response.assessmentStatus()).isEqualTo(AssessmentStatus.COMPLETE);
		assertThat(response.warnings()).singleElement().satisfies(w -> {
			assertThat(w.componentIngredientId()).isEqualTo(Long.toString(second));
			assertThat(w.componentVerification()).isEqualTo(Verification.VERIFIED);
			assertThat(w.source().sourceId()).isEqualTo(Long.toString(kub));
		});
		assertThat(response.checkedScope().datasetVersionId()).isEqualTo(Long.toString(dataset));
		assertThat(response.checkedScope().checkedComponents()).hasSize(2);

		// Another patient with no list is assessed on their own (empty) profile.
		ProfileTestAccess.login(other, "ROLE_PATIENT");
		var theirs = service().assess(new ActiveAllergyAssessmentRequest(product, true));
		assertThat(theirs.warnings()).isEmpty();
		assertThat(theirs.unavailableChecks()).extracting(c -> c.code()).containsExactly(CheckCode.ALLERGY_LIST_NOT_RECORDED);
	}

	/** PR #19 review, on the real catalog: the component's KÜB was superseded, so no current KÜB documents it. */
	@Test
	void supersededKubKeepsTheWarningButMarksItNotSourceConfirmed() {
		long allergen = ingredient(null);
		long product = product("VERIFIED", allergen);
		approve(product, "record", "active_ingredients");
		mapToSelf(allergen);
		storage.activeAllergies(allergen);

		var sourced = service().assess(new ActiveAllergyAssessmentRequest(product, true));
		assertThat(sourced.assessmentStatus()).isEqualTo(AssessmentStatus.COMPLETE);
		assertThat(sourced.warnings()).singleElement().satisfies(w -> {
			assertThat(w.source().sourceId()).isEqualTo(Long.toString(kub));
			assertThat(w.sourceStatus()).isEqualTo(SourceStatus.CURRENT_KUB);
		});

		jdbc.update("UPDATE source_document SET superseded_by_source_id=? WHERE source_id=?", source("SMPC_KUB"), kub);
		var unsourced = service().assess(new ActiveAllergyAssessmentRequest(product, true));
		assertThat(unsourced.assessmentStatus()).isEqualTo(AssessmentStatus.INCOMPLETE);
		assertThat(unsourced.warnings()).singleElement().satisfies(w -> {
			assertThat(w.componentIngredientId()).isEqualTo(Long.toString(allergen));
			assertThat(w.source()).isNull();
			assertThat(w.sourceStatus()).isEqualTo(SourceStatus.CURRENT_KUB_NOT_FOUND);
			assertThat(w.message()).contains("kaynağı bulunamadı", "kaynakla doğrulanmadı");
		});
		assertThat(unsourced.unavailableChecks()).singleElement().satisfies(c -> {
			assertThat(c.code()).isEqualTo(CheckCode.COMPONENT_SOURCE_MISSING);
			assertThat(c.ingredientIds()).containsExactly(Long.toString(allergen));
		});
		assertThat(unsourced.noMatch()).isNull();
	}

	@Test
	void currentDataShapeWithEmptyMoietiesKeepsTheWarningButIsIncomplete() {
		long first = ingredient(null);
		long second = ingredient(null);
		long product = product("VERIFIED", first, second);
		approve(product, "record", "active_ingredients");
		storage.activeAllergies(second);
		var response = service().assess(new ActiveAllergyAssessmentRequest(product, true));
		assertThat(response.assessmentStatus()).isEqualTo(AssessmentStatus.INCOMPLETE);
		assertThat(response.warnings()).extracting(w -> w.componentIngredientId()).containsExactly(Long.toString(second));
		assertThat(response.unavailableChecks()).extracting(c -> c.code()).containsExactly(CheckCode.MOIETY_MAPPING_MISSING);
		assertThat(response.noMatch()).isNull();
	}

	@Test
	void retiredAndUnknownAllergiesFromTheProfile() {
		long kept = ingredient(null);
		long product = product("VERIFIED", kept);
		approve(product, "record", "active_ingredients");
		jdbc.update("INSERT INTO active_ingredient_retirement (ingredient_id,dataset_version_id) VALUES (?,?)", kept, dataset);
		storage.activeAllergies(kept, Long.MAX_VALUE - 1);
		var response = service().assess(new ActiveAllergyAssessmentRequest(product, true));
		assertThat(response.warnings()).singleElement().satisfies(w -> assertThat(w.allergyRetired()).isTrue());
		assertThat(response.unavailableChecks()).extracting(c -> c.code()).containsExactly(CheckCode.ALLERGY_REFERENCE_UNKNOWN);
	}

	@Test
	void noneReportedOnAReviewedProductIsCompleteWithScopedNoMatch() {
		long product = product("VERIFIED", ingredient(null));
		approve(product, "record", "active_ingredients");
		storage.declareNoActiveAllergies();
		var response = service().assess(new ActiveAllergyAssessmentRequest(product, true));
		assertThat(response.assessmentStatus()).isEqualTo(AssessmentStatus.COMPLETE);
		assertThat(response.noMatch().basis()).isEqualTo(NoMatchBasis.NONE_REPORTED);
	}

	@Test
	void hiddenProductAndMissingRegistrationAreNotAssessed() {
		long hidden = product("VERIFIED", ingredient(null));
		assertThat(service().assess(new ActiveAllergyAssessmentRequest(hidden, true)).reason())
				.isEqualTo(Reason.PRODUCT_NOT_AVAILABLE);
		approve(hidden, "record");
		long stranger = storage.account();
		ProfileTestAccess.login(stranger, "ROLE_PATIENT");
		assertThat(service().assess(new ActiveAllergyAssessmentRequest(hidden, true)).reason())
				.isEqualTo(Reason.PROFILE_UNAVAILABLE);
	}

	// ---- Synthetic fixture ----

	private ActiveAllergyAssessmentService service() {
		return new ActiveAllergyAssessmentService(catalog, storage.reader());
	}

	/** Makes each id its own moiety: a known, one-level parent. */
	private void mapToSelf(long... ids) {
		for (long id : ids) {
			jdbc.update("UPDATE active_ingredient SET moiety_ingredient_id=? WHERE ingredient_id=?", id, id);
		}
	}

	private long ingredient(Long moiety) {
		String name = "sentetik-" + token + "-" + UUID.randomUUID().toString().substring(0, 8);
		return insert("INSERT INTO active_ingredient (standard_name, name_tr, moiety_ingredient_id) VALUES (?, ?, ?)",
				name, name, moiety);
	}

	private long source(String type) {
		return insert("""
				INSERT INTO source_document(document_type,title,url,document_version_date,access_date,last_review_date,file_sha256)
				VALUES (?, 'Sentetik belge', ?, '2026-01-01', '2026-01-02', '2026-01-03', ?)
				""", type, "https://example.invalid/" + UUID.randomUUID(), "0".repeat(64));
	}

	private long product(String status, long... ingredients) {
		long product = insert("""
				INSERT INTO medication_product(product_name,form_id,is_combination,primary_source_id,dataset_version_id,
					validation_status,last_review_date) VALUES (?, ?, ?, ?, ?, ?, '2026-01-03')
				""", "Sentetik-" + token, form, ingredients.length > 1, kub, dataset, status);
		link(product, kub);
		for (long ingredient : ingredients) {
			component(product, ingredient, kub);
		}
		return product;
	}

	private void link(long product, long source) {
		jdbc.update("INSERT INTO medication_source(medication_id, source_id) VALUES (?,?)", product, source);
	}

	private void component(long product, long ingredient, long source) {
		jdbc.update("""
				INSERT INTO medication_active_ingredient(medication_id, ingredient_id, strength_value, strength_unit_id,
				  concentration_basis, strength_text_source, normalized_strength, source_id, source_section,
				  verification_status, dataset_version_id)
				VALUES (?, ?, 1, ?, 'PER_UNIT_DOSE', '1 mg', 1, ?, '2', 'VERIFIED', ?)
				""", product, ingredient, unit, source, dataset);
	}

	private void approve(long product, String... fields) {
		jdbc.update("""
				INSERT INTO validation_record(medication_id,reviewer,review_date,outcome,checked_fields,dataset_version_id)
				VALUES (?, 'Sentetik test', '2026-01-03', 'APPROVED', CAST(? AS JSON), ?)
				""", product, "[\"" + String.join("\",\"", fields) + "\"]", dataset);
	}

	private long insert(String sql, Object... values) {
		var key = new GeneratedKeyHolder();
		jdbc.update(connection -> {
			var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
			for (int i = 0; i < values.length; i++) {
				statement.setObject(i + 1, values[i]);
			}
			return statement;
		}, key);
		return key.getKey().longValue();
	}
}
