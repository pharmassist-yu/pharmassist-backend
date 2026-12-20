package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileRecords.*;

import java.util.UUID;
import java.util.function.LongPredicate;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Test-only access to real encrypted profile storage for other packages' database tests (SCRUM-134).
 * Ephemeral test key, a registration predicate instead of TCKN records, and synthetic accounts only.
 * Allergy references are not checked against the catalog here, so unknown ids can be stored on purpose.
 */
public final class ProfileTestAccess {

	private final JdbcTemplate jdbc;
	private final ProfileRepository repository;

	private ProfileTestAccess(JdbcTemplate jdbc, ProfileRepository repository) {
		this.jdbc = jdbc;
		this.repository = repository;
	}

	public static ProfileTestAccess storage(JdbcTemplate jdbc, PlatformTransactionManager manager,
			LongPredicate registered) {
		var crypto = ProfileEncryptionServiceTest.encryption(new ProfileEncryptionServiceTest.TestKeys());
		return new ProfileTestAccess(jdbc, ProfileRepositoryTest.repository(jdbc, manager, crypto, registered::test));
	}

	public ProfileAllergyReader reader() {
		return new ProfileAllergyReader(repository);
	}

	/** A synthetic patient account. */
	public long account() {
		String email = UUID.randomUUID() + "@example.invalid";
		jdbc.update("""
				INSERT INTO user_account (email, full_name, password_hash, role)
				VALUES (?, 'Synthetic Patient', '$argon2id$synthetic', 'PATIENT')
				""", email);
		return jdbc.queryForObject("SELECT account_id FROM user_account WHERE email=?", Long.class, email);
	}

	public static void login(long account, String role) {
		ProfileRepositoryTest.login(account, role);
	}

	/** Adds active ingredient allergies for the signed-in account, starting from an untouched list. */
	public void activeAllergies(long... ingredientIds) {
		long version = repository.list(Kind.ACTIVE).version();
		for (long id : ingredientIds) {
			version = repository.add(version, new ActiveAllergy(id)).version();
		}
	}

	public void declareNoActiveAllergies() {
		repository.declare(Kind.ACTIVE, repository.list(Kind.ACTIVE).version(), Status.NONE_REPORTED);
	}

	public void excipientAllergies(long... excipientIds) {
		long version = repository.list(Kind.EXCIPIENT).version();
		for (long id : excipientIds) {
			version = repository.add(version, new ExcipientAllergy(id)).version();
		}
	}
}
