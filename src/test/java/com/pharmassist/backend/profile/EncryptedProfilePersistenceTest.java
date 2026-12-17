package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileRecords.*;
import static com.pharmassist.backend.profile.ProfileRepositoryTest.login;
import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import com.pharmassist.backend.medication.ActiveIngredientCatalog;
import com.pharmassist.backend.medication.ExcipientCatalog;
import com.pharmassist.backend.profile.DemographicsInput.Demographics;
import com.pharmassist.backend.profile.MedicationInput.*;
import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;
import com.pharmassist.backend.auth.TcknRegistrationStatus;

/** Requires the project's verified disposable MySQL fixture. Test doubles are private to this instance. */
@IsolatedDatabaseTest
@Transactional
class EncryptedProfilePersistenceTest {
	@Autowired ProfileCatalogResolver catalogs;
	@Autowired JdbcTemplate jdbc;
	@Autowired PlatformTransactionManager manager;
	private ProfileRepository repo;
	private long first;
	private long second;

	@BeforeEach
	void setup() {
		first = account();
		second = account();
		repo = ProfileRepositoryTest.repository(jdbc, manager,
				ProfileEncryptionServiceTest.encryption(new ProfileEncryptionServiceTest.TestKeys()),
				id -> id == first || id == second);
		login(first, "ROLE_PATIENT");
	}

	@AfterEach
	void clear() {
		SecurityContextHolder.clearContext();
	}

	private long account() {
		String email = UUID.randomUUID() + "@example.invalid";
		jdbc.update("""
				INSERT INTO user_account (email, full_name, password_hash, role)
				VALUES (?, 'Synthetic Patient', '$argon2id$synthetic', 'PATIENT')
				""", email);
		return jdbc.queryForObject("SELECT account_id FROM user_account WHERE email=?", Long.class, email);
	}

	@Test
	void realActiveLookupGuardsEncryptedAddUpdateAndRemoval() {
		var beans = new StaticListableBeanFactory();
		beans.addBean("registration", (TcknRegistrationStatus) id -> id == first);
		var storage = new ProfileRepository(jdbc, ProfileEncryptionServiceTest.encryption(new ProfileEncryptionServiceTest.TestKeys()),
				beans.getBeanProvider(TcknRegistrationStatus.class), manager, catalogs);
		var service = new ProfileListService(storage);
		long a = ingredient();
		long b = ingredient();
		var options = new ActiveIngredientCatalog(jdbc).list().stream().map(ActiveIngredientCatalog.Ingredient::activeIngredientId).toList();
		assertThat(options).contains(a, b);
		var added = service.add(Kind.ACTIVE, 0, Map.of("type", "ACTIVE", "activeIngredientId", a));
		UUID id = added.entries().getFirst().id();
		assertThat(service.list(Kind.ACTIVE)).isEqualTo(added);
		assertThat(service.list(Kind.EXCIPIENT).status()).isEqualTo(Status.NOT_RECORDED);
		service.update(Kind.ACTIVE, 1, id, 1, Map.of("type", "ACTIVE", "activeIngredientId", b));
		assertThat(service.list(Kind.ACTIVE).entries()).containsExactly(new Entry(id, 2, new ActiveAllergy(b)));
		long retirementDataset = insert("INSERT INTO dataset_version(version_label) VALUES (?)",
				"retire-" + UUID.randomUUID().toString().substring(0, 8));
		jdbc.update("INSERT INTO active_ingredient_retirement (ingredient_id,dataset_version_id) VALUES (?,?)",
				b, retirementDataset);
		assertThat(new ActiveIngredientCatalog(jdbc).list()).extracting(ActiveIngredientCatalog.Ingredient::activeIngredientId)
				.contains(a).doesNotContain(b);
		assertThatThrownBy(() -> service.add(Kind.ACTIVE, 2, Map.of("type", "ACTIVE", "activeIngredientId", b)))
				.hasMessage("INVALID_REFERENCE");
		assertThat(service.list(Kind.ACTIVE).entries()).containsExactly(new Entry(id, 2, new ActiveAllergy(b)));
		service.delete(Kind.ACTIVE, 2, id, 2);
		assertThat(service.list(Kind.ACTIVE).status()).isEqualTo(Status.NOT_RECORDED);
		assertThatThrownBy(() -> service.add(Kind.ACTIVE, 3, Map.of("ingredientId", Long.MAX_VALUE)))
				.hasMessage("INVALID_REFERENCE");
		assertThat(service.list(Kind.ACTIVE).version()).isEqualTo(3);
	}

	private long ingredient() {
		String label = "synthetic-" + UUID.randomUUID();
		jdbc.update("INSERT INTO active_ingredient (standard_name, name_tr) VALUES (?, ?)", label, label);
		return jdbc.queryForObject("SELECT ingredient_id FROM active_ingredient WHERE standard_name=?", Long.class, label);
	}

	@Test
	void personalDataSurvivesSessionChangeAndNeverAppearsInTheStoredPayload() {
		var data = new Demographics(LocalDate.of(1992, 2, 29), "synthetic-marker", false, null);
		var saved = repo.saveDemographics(0, data);
		assertThat(saved.version()).isOne();
		byte[] envelope = jdbc.queryForObject("SELECT sealed_payload FROM patient_health_profile WHERE account_id=?",
				byte[].class, first);
		assertThat(new String(envelope, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("synthetic-marker", "1992-02-29");
		login(second, "ROLE_PATIENT");
		assertThat(repo.demographics().version()).isZero();
		login(first, "ROLE_PATIENT");
		assertThat(repo.demographics()).isEqualTo(saved);
		repo.saveDemographics(1, new Demographics(null, null, null, false));
		assertThatThrownBy(() -> repo.saveDemographics(1, data)).hasMessage("CONFLICT");
		assertThat(repo.demographics().data().birthDate()).isNull();
	}

	@Test
	void restoresABackedUpProfileRowWithTheOriginalKey() {
		String key = EnvironmentProfileKeyProviderTest.randomKey();
		var writer = ProfileRepositoryTest.repository(jdbc, manager, ProfileEncryptionServiceTest.encryption(
				EnvironmentProfileKeyProvider.fromEnvironment(key)), id -> id == first);
		var saved = writer.saveDemographics(0, new Demographics(LocalDate.of(1992, 2, 29), "FEMALE", false, true));
		byte[] backup = jdbc.queryForObject("SELECT sealed_payload FROM patient_health_profile WHERE account_id=?",
				byte[].class, first);
		jdbc.update("DELETE FROM patient_health_profile WHERE account_id=?", first);
		assertThat(writer.demographics().version()).isZero();
		jdbc.update("INSERT INTO patient_health_profile (account_id,row_version,sealed_payload) VALUES (?,?,?)",
				first, saved.version(), backup);
		var restored = ProfileRepositoryTest.repository(jdbc, manager, ProfileEncryptionServiceTest.encryption(
				EnvironmentProfileKeyProvider.fromEnvironment(key)), id -> id == first);
		assertThat(restored.demographics()).isEqualTo(saved);
		var wrongKey = ProfileRepositoryTest.repository(jdbc, manager, ProfileEncryptionServiceTest.encryption(
				EnvironmentProfileKeyProvider.fromEnvironment(EnvironmentProfileKeyProviderTest.randomKey())), id -> id == first);
		assertThatThrownBy(wrongKey::demographics).isInstanceOf(ProfileStorageException.class);
		assertThat(restored.demographics()).isEqualTo(saved);
	}

	/** Synthetic backup of every profile table: key, ownership and version checks survive a restore. */
	@Test
	void restoresAFullSyntheticProfileWithoutLosingOwnershipOrVersions() {
		String key = EnvironmentProfileKeyProviderTest.randomKey();
		var writer = ProfileRepositoryTest.repository(jdbc, manager, ProfileEncryptionServiceTest.encryption(
				EnvironmentProfileKeyProvider.fromEnvironment(key)), id -> id == first || id == second);
		var personal = writer.saveDemographics(0, new Demographics(LocalDate.of(1990, 1, 31), "MALE", null, false));
		var conditions = writer.add(0, new Condition(21));
		var allergies = writer.add(0, new ActiveAllergy(22));
		var medications = writer.add(0, new Medication(23, 3,
				new Dosage(new BigDecimal("0.5"), 1, FrequencyType.AS_NEEDED, null, null, null)));
		medications = writer.add(1, new Medication(23, 3,
				new Dosage(BigDecimal.ONE, 1, FrequencyType.AS_NEEDED, null, null, null)));
		var excipients = writer.declare(Kind.EXCIPIENT, 0, Status.NONE_REPORTED);

		var profileBackup = jdbc.queryForList(
				"SELECT account_id,row_version,sealed_payload FROM patient_health_profile WHERE account_id=?", first);
		var stateBackup = jdbc.queryForList(
				"SELECT account_id,list_kind,row_version,sealed_payload FROM patient_profile_list_state WHERE account_id=?", first);
		var entryBackup = jdbc.queryForList(
				"SELECT account_id,list_kind,entry_id,row_version,sealed_payload FROM patient_profile_entry WHERE account_id=?", first);
		assertThat(stateBackup).hasSize(4);
		assertThat(entryBackup).hasSize(4);

		jdbc.update("DELETE FROM patient_profile_entry WHERE account_id=?", first);
		jdbc.update("DELETE FROM patient_profile_list_state WHERE account_id=?", first);
		jdbc.update("DELETE FROM patient_health_profile WHERE account_id=?", first);
		assertThat(writer.list(Kind.MEDICATION).status()).isEqualTo(Status.NOT_RECORDED);
		for (var row : profileBackup) {
			jdbc.update("INSERT INTO patient_health_profile (account_id,row_version,sealed_payload) VALUES (?,?,?)",
					row.get("account_id"), row.get("row_version"), row.get("sealed_payload"));
		}
		for (var row : stateBackup) {
			jdbc.update("INSERT INTO patient_profile_list_state (account_id,list_kind,row_version,sealed_payload) VALUES (?,?,?,?)",
					row.get("account_id"), row.get("list_kind"), row.get("row_version"), row.get("sealed_payload"));
		}
		for (var row : entryBackup) {
			jdbc.update("INSERT INTO patient_profile_entry (account_id,list_kind,entry_id,row_version,sealed_payload) VALUES (?,?,?,?,?)",
					row.get("account_id"), row.get("list_kind"), row.get("entry_id"), row.get("row_version"), row.get("sealed_payload"));
		}

		var restored = ProfileRepositoryTest.repository(jdbc, manager, ProfileEncryptionServiceTest.encryption(
				EnvironmentProfileKeyProvider.fromEnvironment(key)), id -> id == first || id == second);
		var whole = restored.healthProfile();
		assertThat(whole.personal()).isEqualTo(personal);
		assertThat(whole.conditions()).isEqualTo(conditions);
		assertThat(whole.active()).isEqualTo(allergies);
		assertThat(whole.medications()).isEqualTo(medications);
		assertThat(whole.medications().entries()).hasSize(2);
		assertThat(whole.excipient()).isEqualTo(excipients);

		var missingKey = ProfileRepositoryTest.repository(jdbc, manager, ProfileEncryptionServiceTest.encryption(),
				id -> id == first);
		assertThatThrownBy(missingKey::healthProfile).hasMessage("UNAVAILABLE");
		var wrongKey = ProfileRepositoryTest.repository(jdbc, manager, ProfileEncryptionServiceTest.encryption(
				EnvironmentProfileKeyProvider.fromEnvironment(EnvironmentProfileKeyProviderTest.randomKey())), id -> id == first);
		assertThatThrownBy(wrongKey::healthProfile).isInstanceOf(ProfileStorageException.class);

		// A row restored under another account is bound to its owner and cannot be read there.
		jdbc.update("INSERT INTO patient_health_profile (account_id,row_version,sealed_payload) VALUES (?,?,?)",
				second, personal.version(), profileBackup.getFirst().get("sealed_payload"));
		login(second, "ROLE_PATIENT");
		assertThatThrownBy(restored::demographics).hasMessage("CORRUPT");
		login(first, "ROLE_PATIENT");

		// Version checks continue from the restored versions: stale writes change nothing.
		var stale = new Medication(23, 3, new Dosage(new BigDecimal("2"), 1, FrequencyType.AS_NEEDED, null, null, null));
		assertThatThrownBy(() -> restored.add(1, stale)).hasMessage("CONFLICT");
		assertThatThrownBy(() -> restored.saveDemographics(0, personal.data())).isInstanceOf(ProfileStorageException.class);
		assertThat(restored.healthProfile().medications()).isEqualTo(medications);
		assertThat(restored.add(medications.version(), stale).entries()).hasSize(3);
	}

	@Test
	void independentListsPreserveStatesAndItemVersions() {
		for (Item item : List.of(new Condition(12), new ActiveAllergy(12), new ExcipientAllergy(12),
				new Medication(13, 3, new Dosage(new BigDecimal("0.125"), 1, FrequencyType.AS_NEEDED, null, null, null)))) {
			Kind kind = item.kind();
			assertThat(repo.list(kind).status()).isEqualTo(Status.NOT_RECORDED);
			repo.declare(kind, 0, Status.NONE_REPORTED);
			assertThat(repo.list(kind).status()).isEqualTo(Status.NONE_REPORTED);
			var added = repo.add(1, item);
			assertThat(repo.list(kind)).isEqualTo(added);
			var id = added.entries().getFirst().id();
			repo.replace(2, id, 1, item);
			assertThat(repo.list(kind).entries().getFirst().version()).isEqualTo(2);
			repo.remove(kind, 3, id, 2);
			assertThat(repo.list(kind)).isEqualTo(new Snapshot(kind, 4, Status.NOT_RECORDED, List.of()));
		}
	}

	@Test
	void anotherPatientCannotReadOrDeleteAnEntryEvenWithItsExactIdAndVersions() {
		var firstList = repo.add(0, new Condition(1));
		login(second, "ROLE_PATIENT");
		assertThat(repo.list(Kind.CONDITION).entries()).isEmpty();
		var secondList = repo.add(0, new Condition(2));
		assertThatThrownBy(() -> repo.remove(Kind.CONDITION, 1, firstList.entries().getFirst().id(), 1))
				.hasMessage("CONFLICT");
		assertThat(repo.list(Kind.CONDITION)).isEqualTo(secondList);
		login(first, "ROLE_PATIENT");
		assertThat(repo.list(Kind.CONDITION)).isEqualTo(firstList);
	}

	@Test
	void duplicateAndStaleEditsNeverChangeTheSavedList() {
		var saved = repo.add(0, new ExcipientAllergy(1));
		var id = saved.entries().getFirst().id();
		assertThatThrownBy(() -> repo.add(1, new ExcipientAllergy(1))).hasMessage("DUPLICATE");
		assertThatThrownBy(() -> repo.declare(Kind.EXCIPIENT, 1, Status.NONE_REPORTED)).hasMessage("INVALID_STATE");
		assertThatThrownBy(() -> repo.replace(1, id, 2, new ExcipientAllergy(2))).hasMessage("CONFLICT");
		assertThatThrownBy(() -> repo.remove(Kind.EXCIPIENT, 0, id, 1)).hasMessage("CONFLICT");
		assertThat(repo.list(Kind.EXCIPIENT)).isEqualTo(saved);
	}

	@Autowired com.pharmassist.backend.medication.ProfileMedicationCatalog medications;

	@Test
	void reviewedMedicationUsesDatabaseUnitAndRetainsSnapshotAfterWithdrawal() {
		String token = UUID.randomUUID().toString().substring(0, 8);
		long form = insert("INSERT INTO pharmaceutical_form(code,name_tr) VALUES (?, 'Synthetic')", "f" + token);
		long unit = insert("INSERT INTO unit(code,dimension,factor_to_base) VALUES (?, 'MASS', 1)", "u" + token);
		long dataset = insert("INSERT INTO dataset_version(version_label) VALUES (?)", "v" + token);
		long source = insert("""
				INSERT INTO source_document(document_type,title,url,document_version_date,access_date,last_review_date,file_sha256)
				VALUES ('SMPC_KUB','Synthetic',?,'2026-01-01','2026-01-02','2026-01-03',?)
				""", "https://example.invalid/" + token, "0".repeat(64));
		long product = insert("""
				INSERT INTO medication_product(product_name,form_id,is_combination,primary_source_id,dataset_version_id,
					validation_status,last_review_date) VALUES (?, ?, 0, ?, ?, 'VERIFIED','2026-01-03')
				""", "Synthetic-" + token, form, source, dataset);
		jdbc.update("INSERT INTO medication_source(medication_id, source_id) VALUES (?,?)", product, source);
		jdbc.update("""
				INSERT INTO validation_record(medication_id,reviewer,review_date,outcome,checked_fields,dataset_version_id)
				VALUES (?, 'Synthetic', '2026-01-03', 'APPROVED', JSON_ARRAY('record'), ?)
				""", product, dataset);
		var service = new ProfileMedicationService(repo, medications);
		var input = new java.util.HashMap<String, Object>(Map.of("medicationId", product, "doseUnitId", unit,
				"doseValue", BigDecimal.ONE, "frequencyType", "REGULAR", "intervalUnit", "DAY",
				"intervalValue", 1, "doseCount", 1));
		UUID id = service.add(0, input).entries().getFirst().id();
		var alternateInput = new java.util.HashMap<>(input);
		alternateInput.put("doseValue", new BigDecimal("0.5"));
		var saved = service.add(1, alternateInput);
		UUID alternateId = saved.entries().stream().map(Entry::id)
				.filter(entryId -> !entryId.equals(id)).findFirst().orElseThrow();
		var invalidDose = new java.util.HashMap<>(input);
		invalidDose.remove("medicationId");
		long time = insert("INSERT INTO unit(code,dimension,factor_to_base) VALUES (?, 'TIME', 1)", "t" + token);
		invalidDose.put("doseUnitId", time);
		assertThatThrownBy(() -> service.update(2, id, 1, invalidDose)).hasMessage("INVALID_UNIT");
		assertThat(repo.list(Kind.MEDICATION)).isEqualTo(saved);
		jdbc.update("UPDATE medication_product SET validation_status='WITHDRAWN' WHERE medication_id=?", product);
		assertThat(medications.product(product)).isEmpty();
		login(second, "ROLE_PATIENT");
		assertThatThrownBy(() -> service.add(0, input)).hasMessage("INVALID_PRODUCT");
		assertThat(repo.list(Kind.MEDICATION).entries()).isEmpty();
		login(first, "ROLE_PATIENT");
		assertThat(repo.list(Kind.MEDICATION)).isEqualTo(saved);
		input.remove("medicationId");
		input.put("doseCount", 2);
		service.update(2, id, 1, input);
		var item = (Medication) repo.list(Kind.MEDICATION).entries().stream()
				.filter(entry -> entry.id().equals(id)).findFirst().orElseThrow().item();
		assertThat(item.productName()).isEqualTo("Synthetic-" + token);
		assertThat(item.datasetVersionId()).isEqualTo(dataset);
		assertThat(item.doseUnitCode()).isEqualTo("u" + token);
		assertThat(item.dosage().doseCount()).isEqualTo(2);
		repo.remove(Kind.MEDICATION, 3, id, 2);
		assertThat(repo.list(Kind.MEDICATION).entries()).extracting(Entry::id).containsExactly(alternateId);
		repo.remove(Kind.MEDICATION, 4, alternateId, 1);
		assertThat(repo.list(Kind.MEDICATION).status()).isEqualTo(Status.NOT_RECORDED);
	}

	@Test
	void realExcipientDictionaryGuardsSelectionAndKeepsRetiredEntriesReadable() {
		var beans = new StaticListableBeanFactory();
		beans.addBean("registration", (TcknRegistrationStatus) id -> id == first || id == second);
		var service = new ProfileListService(new ProfileRepository(jdbc,
				ProfileEncryptionServiceTest.encryption(new ProfileEncryptionServiceTest.TestKeys()),
				beans.getBeanProvider(TcknRegistrationStatus.class), manager, catalogs));
		String token = UUID.randomUUID().toString().substring(0, 8);
		long dataset = insert("INSERT INTO dataset_version(version_label) VALUES (?)", "x" + token);
		long source = insert("""
				INSERT INTO source_document(document_type,title,url,document_version_date,access_date,last_review_date,file_sha256)
				VALUES ('SMPC_KUB','Synthetic',?,'2026-01-01','2026-01-02','2026-01-03',?)
				""", "https://example.invalid/" + token, "0".repeat(64));
		// Synthetic names only. Accent variants stay distinct until a reviewer merges them.
		long kept = insert("INSERT INTO excipient(standard_name,name_tr,dataset_version_id) VALUES (?,?,?)",
				"synthetic-sukroz-" + token, "Sentetik sukroz " + token, dataset);
		long accent = insert("INSERT INTO excipient(standard_name,name_tr,dataset_version_id) VALUES (?,?,?)",
				"synthetic-sükroz-" + token, "Sentetik sükroz " + token, dataset);
		jdbc.update("INSERT INTO excipient_source(excipient_id,source_id,source_text) VALUES (?,?,?)", kept, source, "Synthetic 6.1 text");
		var options = catalogs.excipients().stream().map(ExcipientCatalog.Option::excipientId).toList();
		assertThat(options).contains(kept, accent);

		var added = service.add(Kind.EXCIPIENT, 0, Map.of("type", "EXCIPIENT", "excipientId", kept));
		jdbc.update("UPDATE excipient SET retired=TRUE WHERE excipient_id=?", kept);
		assertThat(catalogs.excipients().stream().map(ExcipientCatalog.Option::excipientId)).doesNotContain(kept);
		assertThat(service.list(Kind.EXCIPIENT)).isEqualTo(added);
		assertThatThrownBy(() -> service.add(Kind.EXCIPIENT, 1, Map.of("type", "EXCIPIENT", "excipientId", kept)))
				.hasMessage("INVALID_REFERENCE");
		assertThatThrownBy(() -> service.add(Kind.EXCIPIENT, 1, Map.of("type", "EXCIPIENT", "excipientId", Long.MAX_VALUE)))
				.hasMessage("INVALID_REFERENCE");
		assertThat(service.list(Kind.EXCIPIENT).version()).isEqualTo(1);
		login(second, "ROLE_PATIENT");
		assertThat(service.list(Kind.EXCIPIENT).entries()).isEmpty();
		assertThatThrownBy(() -> jdbc.update("INSERT INTO excipient(standard_name,name_tr,dataset_version_id) VALUES (?,?,?)",
				"synthetic-sukroz-" + token, "Duplicate", dataset)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("INSERT INTO excipient_source(excipient_id,source_id,source_text) VALUES (?,?,?)",
				kept, Long.MAX_VALUE, "x")).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
	}

	private long insert(String sql, Object... parameters) {
		jdbc.update(sql, parameters);
		// The transactional test keeps both statements on the same MySQL connection.
		return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
	}

	@Test
	void mutationOrderMatchesReloadAndRejectsTamperedIdentity() {
		repo.add(0, new ActiveAllergy(1));
		var both = repo.add(1, new ActiveAllergy(2));
		assertThat(repo.list(Kind.ACTIVE)).isEqualTo(both);
		var firstEntry = both.entries().getFirst();
		var edited = repo.replace(2, firstEntry.id(), 1, new ActiveAllergy(3));
		assertThat(repo.list(Kind.ACTIVE)).isEqualTo(edited);
		jdbc.update("UPDATE patient_profile_entry SET entry_id='invalid' WHERE account_id=? AND entry_id=?",
				first, firstEntry.id().toString());
		assertThatThrownBy(() -> repo.list(Kind.ACTIVE)).hasMessage("CORRUPT").hasNoCause();
	}

	@Test
	void aMissingRowCannotSilentlyTruncateTheAuthenticatedList() {
		repo.add(0, new Condition(10));
		var list = repo.add(1, new Condition(11));
		jdbc.update("DELETE FROM patient_profile_entry WHERE account_id=? AND list_kind=? AND entry_id=?",
				first, "CONDITION", list.entries().getFirst().id().toString());
		assertThatThrownBy(() -> repo.list(Kind.CONDITION)).hasMessage("CORRUPT");
	}
}
