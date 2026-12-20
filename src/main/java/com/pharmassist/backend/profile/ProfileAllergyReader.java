package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileRecords.*;

import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.stereotype.Component;

/**
 * Read-only view of the signed-in patient's <em>active ingredient</em> allergy list, for the SCRUM-134 risk
 * assessment. The excipient list and every other profile section are neither loaded nor decrypted.
 *
 * <p>The owner comes only from the server-side session ({@link ProfileRepository} checks the account id, the
 * PATIENT role, TCKN registration and the key provider before any read). No caller-supplied id is accepted.
 */
@Component
public class ProfileAllergyReader {

	private static final Log log = LogFactory.getLog(ProfileAllergyReader.class);

	/** Mirrors the stored list declaration. */
	public enum ListStatus { NOT_RECORDED, NONE_REPORTED, PRESENT }

	/** Catalog ids from the patient's list; present exactly when the status is PRESENT. */
	public record ActiveAllergies(ListStatus status, Set<Long> ingredientIds) {
		public ActiveAllergies {
			Objects.requireNonNull(status);
			ingredientIds = Set.copyOf(ingredientIds);
		}
		@Override public String toString() { return "ActiveAllergies[redacted]"; }
	}

	/** The list could not be read: no session owner, registration, key provider, storage, or a corrupt record. */
	public static final class Unavailable extends RuntimeException {
		private static final long serialVersionUID = 1L;
		public Unavailable() { super("PROFILE_UNAVAILABLE", null, false, false); }
	}

	private final ProfileRepository profiles;

	ProfileAllergyReader(ProfileRepository profiles) {
		this.profiles = profiles;
	}

	public ActiveAllergies activeIngredientAllergies() {
		Snapshot list;
		try {
			list = profiles.list(Kind.ACTIVE);
		}
		catch (RuntimeException failure) {
			// ProfileStorageException carries fixed reasons only; nothing about the record is passed on.
			// Only the class name is logged: never the exception, its message, the account or the list.
			log.warn("Active allergy list unavailable: " + failure.getClass().getSimpleName());
			throw new Unavailable();
		}
		Set<Long> ids = list.entries().stream().map(entry -> entry.item().catalogId()).collect(Collectors.toSet());
		return new ActiveAllergies(ListStatus.valueOf(list.status().name()), ids);
	}
}
