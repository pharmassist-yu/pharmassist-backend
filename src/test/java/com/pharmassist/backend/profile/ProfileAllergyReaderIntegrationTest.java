package com.pharmassist.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import com.pharmassist.backend.profile.ProfileAllergyReader.ListStatus;
import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;

/**
 * SCRUM-134: the assessment reads only the session owner's active ingredient list from real encrypted storage.
 * Requires the verified disposable MySQL fixture; synthetic accounts and ids only.
 */
@IsolatedDatabaseTest
@Transactional
class ProfileAllergyReaderIntegrationTest {
	@Autowired JdbcTemplate jdbc;
	@Autowired PlatformTransactionManager manager;
	private ProfileTestAccess storage;
	private ProfileAllergyReader reader;
	private long first;
	private long second;
	private long unregistered;

	@BeforeEach
	void setup() {
		var holder = new long[2];
		storage = ProfileTestAccess.storage(jdbc, manager, id -> id == holder[0] || id == holder[1]);
		first = storage.account();
		second = storage.account();
		unregistered = storage.account();
		holder[0] = first;
		holder[1] = second;
		reader = storage.reader();
		ProfileTestAccess.login(first, "ROLE_PATIENT");
	}

	@AfterEach
	void clear() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void listStatesAreReportedForTheSessionOwnerOnly() {
		assertThat(reader.activeIngredientAllergies().status()).isEqualTo(ListStatus.NOT_RECORDED);
		storage.activeAllergies(901, 902);
		var present = reader.activeIngredientAllergies();
		assertThat(present.status()).isEqualTo(ListStatus.PRESENT);
		assertThat(present.ingredientIds()).containsExactlyInAnyOrder(901L, 902L);
		assertThat(present.toString()).doesNotContain("901");

		ProfileTestAccess.login(second, "ROLE_PATIENT");
		assertThat(reader.activeIngredientAllergies().status()).isEqualTo(ListStatus.NOT_RECORDED);
		storage.declareNoActiveAllergies();
		assertThat(reader.activeIngredientAllergies().status()).isEqualTo(ListStatus.NONE_REPORTED);
		assertThat(reader.activeIngredientAllergies().ingredientIds()).isEmpty();

		ProfileTestAccess.login(first, "ROLE_PATIENT");
		assertThat(reader.activeIngredientAllergies().ingredientIds()).containsExactlyInAnyOrder(901L, 902L);
	}

	@Test
	void theExcipientListIsNeitherReturnedNorDecrypted() {
		storage.activeAllergies(903);
		storage.excipientAllergies(77);
		// A broken excipient payload would fail any read that decrypts it.
		jdbc.update("UPDATE patient_profile_list_state SET sealed_payload=? WHERE account_id=? AND list_kind='EXCIPIENT'",
				new byte[] { 1, 2, 3 }, first);
		var allergies = reader.activeIngredientAllergies();
		assertThat(allergies.status()).isEqualTo(ListStatus.PRESENT);
		assertThat(allergies.ingredientIds()).containsExactly(903L);
	}

	@Test
	void aCorruptActiveListIsUnavailableNotEmpty() {
		storage.activeAllergies(904);
		jdbc.update("UPDATE patient_profile_list_state SET sealed_payload=? WHERE account_id=? AND list_kind='ACTIVE'",
				new byte[] { 1, 2, 3 }, first);
		assertThatThrownBy(reader::activeIngredientAllergies).isInstanceOf(ProfileAllergyReader.Unavailable.class)
				.hasMessage("PROFILE_UNAVAILABLE").hasNoCause();
	}

	@Test
	void noSessionOwnerRoleOrRegistrationMeansUnavailable() {
		SecurityContextHolder.clearContext();
		assertThatThrownBy(reader::activeIngredientAllergies).isInstanceOf(ProfileAllergyReader.Unavailable.class);
		ProfileTestAccess.login(first, "ROLE_HEALTHCARE_PERSONNEL");
		assertThatThrownBy(reader::activeIngredientAllergies).isInstanceOf(ProfileAllergyReader.Unavailable.class);
		ProfileTestAccess.login(unregistered, "ROLE_PATIENT");
		assertThatThrownBy(reader::activeIngredientAllergies).isInstanceOf(ProfileAllergyReader.Unavailable.class);
	}
}
