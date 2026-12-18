package com.pharmassist.backend.riskassessment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import com.pharmassist.backend.profile.ProfileTestAccess;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AllergyListStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.AssessmentStatus;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.CheckCode;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Reason;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.UnavailableCheck;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Verification;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SCRUM-144 reference cases (package fixture 1.0.0, PENDING_REVIEW) against the SCRUM-134 rules, on the disposable
 * MySQL fixture.
 *
 * <p>The package is not a verified reference. Its review status is pinned below, so a re-reviewed version has to be
 * brought in on purpose. Products, ingredients and the KÜB source come from the package. They are rebuilt in this
 * test's rolled-back transaction and never touch a real catalog.
 *
 * <p><b>Test-only precondition.</b> SCRUM-111 shows a DRAFT product only after an APPROVED review of its name, form
 * and ingredients. To reach the assessment, each case first proves the product is hidden without a review. It then
 * adds a {@value #TEST_ONLY_REVIEWER} validation record. That record is not a TİTCK or team review, and it exists
 * nowhere but in this rolled-back transaction.
 *
 * <p><b>Agreed API adaptation (TC-03).</b> Fixture 1.0.0 states the logical expectation {@code NO_MATCH}: paracetamol
 * is not amoxicillin. With empty moiety data and a DRAFT record, the API answers {@code INCOMPLETE} with no
 * {@code noMatch}. That keeps the safe rule (team decision 9, option A). The package owner and the independent
 * reviewer accepted this adaptation on 18 December 2026. The fixture itself was not republished. The test pins the
 * fixture's logical expectation and the adapted API result together. A new fixture version changes the pinned
 * SHA-256, so the adaptation has to be checked again.
 */
@com.pharmassist.backend.testsupport.IsolatedDatabaseTest
@Transactional
class ActiveAllergyReferenceCasesTest {

	static final String TEST_ONLY_REVIEWER = "TEST-ONLY SCRUM-144 precondition (not a real review)";

	private static final String FIXTURE = "/scrum-144/risk-scenarios.v1.json";
	/** SHA-256 of fixtures/scrum-144/risk-scenarios.v1.json in pharmassist-data at merge commit c37a1ec. */
	private static final String FIXTURE_SHA256 = "7222d3db8ac474270bd8ee38796e6883c88390c02cfacd5e33f102d7cc1f6509";
	/** The same file's Git blob id in that commit, which ties these bytes to the source repository. */
	private static final String FIXTURE_GIT_BLOB = "91fc314f8921452078b6d920baafafa9afcf804c";
	private static final String DATASET_COMMIT = "d96cc47bb8f34c14de01fee48b8e5a5eed239338";
	/** sources.KUB.sha256 of samples/scrum-119/S18, S07 and S01.json at DATASET_COMMIT, checked against GitHub. */
	private static final Map<String, String> DATASET_KUB_SHA256 = Map.of(
			"TC-01", "5f6296868b75ead9fe9613854296e78e307b40d9c4784db189b5c506e75a75dc",
			"TC-02", "e709f59cc80ee307d0a41f76e9055d8875aee6dc1a81c6e0225ffb885a72385a",
			"TC-03", "11bd44b901095994bec73f28f103a4bbe8318d9002dc406ed4a663826b8d0576");

	private static byte[] bytes;
	private static JsonNode fixture;

	@Autowired JdbcTemplate jdbc;
	@Autowired PlatformTransactionManager manager;
	@Autowired AssessmentCatalogRepository catalog;

	private final String token = UUID.randomUUID().toString().substring(0, 8);
	private long form;
	private long unit;
	private long dataset;
	private ProfileTestAccess storage;
	private final long[] accounts = new long[1];

	@BeforeAll
	static void load() throws IOException {
		try (InputStream in = ActiveAllergyReferenceCasesTest.class.getResourceAsStream(FIXTURE)) {
			assertThat(in).as(FIXTURE).isNotNull();
			bytes = in.readAllBytes();
		}
		fixture = JsonMapper.builder().build().readTree(bytes);
	}

	@BeforeEach
	void setup() {
		form = insert("INSERT INTO pharmaceutical_form(code,name_tr) VALUES (?, 'SCRUM-144 test form')", "s144" + token);
		unit = insert("INSERT INTO unit(code,dimension,factor_to_base) VALUES (?, 'MASS', 1)", "s144" + token);
		dataset = insert("INSERT INTO dataset_version(version_label,notes) VALUES (?, ?)", "s144-" + token,
				"Test-only copy of SCRUM-144 fixture 1.0.0 (scrum-119@" + DATASET_COMMIT.substring(0, 7) + ")");
		storage = ProfileTestAccess.storage(jdbc, manager, id -> id == accounts[0]);
		accounts[0] = storage.account();
		ProfileTestAccess.login(accounts[0], "ROLE_PATIENT");
	}

	@AfterEach
	void clear() {
		SecurityContextHolder.clearContext();
	}

	// ---- Provenance and review status ----

	@Test
	void fixtureIsTheUnchangedFileFromTheSourceCommit() throws NoSuchAlgorithmException {
		assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
				.isEqualTo(FIXTURE_SHA256);
		var blob = MessageDigest.getInstance("SHA-1");
		blob.update(("blob " + bytes.length + "\0").getBytes(StandardCharsets.US_ASCII));
		assertThat(HexFormat.of().formatHex(blob.digest(bytes))).isEqualTo(FIXTURE_GIT_BLOB);

		assertThat(text(fixture, "issue")).isEqualTo("SCRUM-144");
		assertThat(text(fixture, "fixture_version")).isEqualTo("1.0.0");
		assertThat(text(fixture.get("dataset"), "version")).isEqualTo("scrum-119");
		assertThat(text(fixture.get("dataset"), "source_commit")).isEqualTo(DATASET_COMMIT);
		assertThat(fixture.get("synthetic_data_only").asBoolean()).isTrue();
	}

	@Test
	void packageIsStillPendingReviewAndNoCaseIsVerified() {
		assertThat(text(fixture, "review_status")).isEqualTo("PENDING_REVIEW");
		assertThat(cases()).extracting(c -> text(c, "case_id")).containsExactly("TC-01", "TC-02", "TC-03");
		assertThat(cases()).allSatisfy(c -> {
			assertThat(text(c, "case_status")).isEqualTo("READY_FOR_REVIEW");
			assertThat(text(c.get("review"), "status")).isEqualTo("PENDING_REVIEW");
			assertThat(c.get("blocked_reason").isNull()).isTrue();
		});
	}

	@Test
	void eachCaseCitesTheKubShaRecordedInTheDatasetCommit() {
		assertThat(cases()).allSatisfy(c -> {
			assertThat(text(c.get("evidence"), "document")).isEqualTo("KUB");
			assertThat(text(c.get("evidence"), "dataset_recorded_sha256"))
					.isEqualTo(DATASET_KUB_SHA256.get(text(c, "case_id")));
		});
	}

	// ---- Cases ----

	@Test
	void tc01MatchesTheDiflucortoloneComponentButStaysIncomplete() {
		JsonNode tc = testCase("TC-01");
		assertThat(text(tc.get("expected"), "allergy_result")).isEqualTo("MATCH");
		var built = build(tc);
		storage.activeAllergies(built.ingredient("Diflukortolon valerat"));

		var response = assess(built);
		assertThat(response.assessmentStatus()).isEqualTo(AssessmentStatus.INCOMPLETE);
		assertThat(response.medication().catalogStatus()).isEqualTo(Verification.UNVERIFIED);
		assertThat(response.warnings()).singleElement().satisfies(w -> {
			assertThat(w.componentIngredientId()).isEqualTo(id(built.ingredient("Diflukortolon valerat")));
			assertThat(w.ingredientName()).isEqualTo(strings(tc.get("expected").get("matched_ingredients")).getFirst());
			assertThat(w.componentVerification()).isEqualTo(Verification.VERIFIED);
			assertThat(w.source().sourceId()).isEqualTo(id(built.source()));
			assertThat(w.source().url()).isEqualTo(text(tc.get("evidence"), "url"));
			assertThat(w.sourceStatus()).isEqualTo(ActiveAllergyAssessmentResponse.SourceStatus.CURRENT_KUB);
		});
		assertThat(codes(response)).containsExactlyInAnyOrder(CheckCode.PRODUCT_RECORD_NOT_VERIFIED,
				CheckCode.MOIETY_MAPPING_MISSING);
		assertThat(pairs(response, CheckCode.MOIETY_MAPPING_MISSING)).containsExactly(
				tuple(id(built.ingredient("Diflukortolon valerat")), id(built.ingredient("İzokonazol nitrat"))));
		assertThat(response.checkedScope().checkedComponents()).hasSize(2);
		assertThat(response.noMatch()).isNull();
		assertThat(response.notice()).isNotNull();
	}

	@Test
	void tc02UnknownAllergyHistoryIsIncompleteWithoutAWarning() {
		JsonNode tc = testCase("TC-02");
		assertThat(text(tc.get("patient"), "allergy_history_status")).isEqualTo("UNKNOWN");
		assertThat(text(tc.get("expected"), "allergy_result")).isEqualTo("INSUFFICIENT_DATA");
		var built = build(tc);
		// UNKNOWN history: the patient never recorded an active allergy list.

		var response = assess(built);
		assertThat(response.assessmentStatus()).isEqualTo(AssessmentStatus.INCOMPLETE);
		assertThat(response.warnings()).isEmpty();
		assertThat(codes(response)).containsExactlyInAnyOrder(CheckCode.PRODUCT_RECORD_NOT_VERIFIED,
				CheckCode.ALLERGY_LIST_NOT_RECORDED);
		assertThat(response.checkedScope().allergyListStatus()).isEqualTo(AllergyListStatus.NOT_RECORDED);
		assertThat(response.checkedScope().checkedComponents()).hasSize(2);
		assertThat(response.noMatch()).isNull();
		assertThat(response.notice()).isNotNull();
	}

	@Test
	void tc03AgreedApiAdaptationIsIncompleteWithoutNoMatch() {
		JsonNode tc = testCase("TC-03");
		// Fixture 1.0.0's logical expectation; the agreed API result for it is asserted below (class comment).
		assertThat(text(tc.get("expected"), "allergy_result")).isEqualTo("NO_MATCH");
		assertThat(tc.get("expected").get("informational_message_required").asBoolean()).isTrue();
		var built = build(tc);
		long amoxicillin = ingredient("Amoksisilin");
		storage.activeAllergies(amoxicillin);

		var response = assess(built);
		assertThat(response.assessmentStatus()).isEqualTo(AssessmentStatus.INCOMPLETE);
		assertThat(response.warnings()).isEmpty();
		assertThat(response.noMatch()).as("no 'no match' message while moiety data and record review are missing")
				.isNull();
		assertThat(codes(response)).containsExactlyInAnyOrder(CheckCode.PRODUCT_RECORD_NOT_VERIFIED,
				CheckCode.MOIETY_MAPPING_MISSING);
		assertThat(pairs(response, CheckCode.MOIETY_MAPPING_MISSING))
				.containsExactly(tuple(id(amoxicillin), id(built.ingredient("parasetamol"))));
		assertThat(response.checkedScope().checkedAllergyIngredientIds()).containsExactly(id(amoxicillin));
		assertThat(response.notice()).isNotNull();
	}

	// ---- Building a case ----

	private record Built(long product, long source, Map<String, Long> ingredients) {
		long ingredient(String name) {
			Long id = ingredients.get(name);
			assertThat(id).as("ingredient %s in the package", name).isNotNull();
			return id;
		}
	}

	/** Rebuilds the case's product, proves SCRUM-111 hides it, then adds the test-only review. */
	private Built build(JsonNode tc) {
		JsonNode product = tc.get("product");
		JsonNode evidence = tc.get("evidence");
		assertThat(text(product, "record_validation_status")).isEqualTo("DRAFT");
		assertThat(text(product, "ingredient_verification_status")).isEqualTo("VERIFIED");

		long source = insert("""
				INSERT INTO source_document(document_type,title,url,document_version_date,access_date,last_review_date,
					file_sha256) VALUES ('SMPC_KUB', ?, ?, ?, ?, ?, ?)
				""", text(evidence, "document_title"), text(evidence, "url"), text(evidence, "document_date"),
				text(tc.get("review"), "review_date"), text(tc.get("review"), "review_date"),
				text(evidence, "dataset_recorded_sha256"));
		List<String> names = strings(product.get("active_ingredients"));
		long medication = insert("""
				INSERT INTO medication_product(product_name,form_id,is_combination,primary_source_id,dataset_version_id,
					name_status,form_status,route_status,validation_status)
				VALUES (?, ?, ?, ?, ?, 'VERIFIED', 'VERIFIED', 'VERIFIED', 'DRAFT')
				""", text(product, "name"), form, names.size() > 1, source, dataset);
		jdbc.update("INSERT INTO medication_source(medication_id, source_id) VALUES (?,?)", medication, source);
		Map<String, Long> ingredients = new LinkedHashMap<>();
		for (String name : names) {
			long ingredient = ingredient(name);
			ingredients.put(name, ingredient);
			jdbc.update("""
					INSERT INTO medication_active_ingredient(medication_id, ingredient_id, strength_value,
					  strength_unit_id, concentration_basis, strength_text_source, normalized_strength, source_id,
					  source_section, verification_status, dataset_version_id)
					VALUES (?, ?, 1, ?, 'PER_UNIT_DOSE', 'SCRUM-144 test-only placeholder', 1, ?, '2', 'VERIFIED', ?)
					""", medication, ingredient, unit, source, dataset);
		}

		// SCRUM-111, independently of the test-only review: a DRAFT product without an APPROVED review is hidden.
		assertThat(catalog.visibleProduct(medication)).isEmpty();
		var hidden = service().assess(new ActiveAllergyAssessmentRequest(medication, true));
		assertThat(hidden.assessmentStatus()).isEqualTo(AssessmentStatus.NOT_ASSESSED);
		assertThat(hidden.reason()).isEqualTo(Reason.PRODUCT_NOT_AVAILABLE);

		jdbc.update("""
				INSERT INTO validation_record(medication_id,reviewer,review_date,outcome,checked_fields,issues,
					dataset_version_id)
				VALUES (?, ?, CURRENT_DATE, 'APPROVED',
					JSON_ARRAY('product_name', 'pharmaceutical_form', 'active_ingredients'), ?, ?)
				""", medication, TEST_ONLY_REVIEWER,
				"Test-only visibility precondition; not a TİTCK or team review", dataset);
		assertThat(catalog.visibleProduct(medication)).isPresent();
		return new Built(medication, source, ingredients);
	}

	/** Package data has no moiety mapping, so none is set here either. */
	private long ingredient(String name) {
		return insert("INSERT INTO active_ingredient (standard_name, name_tr) VALUES (?, ?)",
				"scrum144-" + token + "-" + name, name);
	}

	private ActiveAllergyAssessmentResponse assess(Built built) {
		return service().assess(new ActiveAllergyAssessmentRequest(built.product(), true));
	}

	private ActiveAllergyAssessmentService service() {
		return new ActiveAllergyAssessmentService(catalog, storage.reader());
	}

	// ---- Helpers ----

	private static List<JsonNode> cases() {
		List<JsonNode> cases = new ArrayList<>();
		fixture.get("cases").forEach(cases::add);
		return cases;
	}

	private static JsonNode testCase(String id) {
		return cases().stream().filter(c -> id.equals(text(c, "case_id"))).findFirst().orElseThrow();
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node.get(field);
		assertThat(value).as(field).isNotNull();
		return value.asString();
	}

	private static List<String> strings(JsonNode array) {
		List<String> values = new ArrayList<>();
		array.forEach(value -> values.add(value.asString()));
		return values;
	}

	private static List<CheckCode> codes(ActiveAllergyAssessmentResponse response) {
		return response.unavailableChecks().stream().map(UnavailableCheck::code).toList();
	}

	private static List<org.assertj.core.groups.Tuple> pairs(ActiveAllergyAssessmentResponse response,
			CheckCode code) {
		return response.unavailableChecks().stream().filter(c -> c.code() == code).findFirst().orElseThrow().pairs()
				.stream().map(p -> tuple(p.allergyIngredientId(), p.componentIngredientId())).toList();
	}

	private static String id(long value) {
		return Long.toString(value);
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
