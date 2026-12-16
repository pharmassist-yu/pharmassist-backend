package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileRecords.*;
import static com.pharmassist.backend.profile.ProfileStorageException.Reason.*;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongFunction;
import java.util.function.UnaryOperator;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.pharmassist.backend.auth.TcknRegistrationStatus;
import com.pharmassist.backend.profile.DemographicsInput.Demographics;
import com.pharmassist.backend.profile.ProfileEncryptionService.Binding;

/**
 * Session-scoped access only. Payloads never leave this layer as ciphertext.
 * The enclosing list version serializes membership, duplicate and declaration changes.
 * Entry CAS also protects stale edit forms. Independent lists never share a write lock.
 */
@Repository
class ProfileRepository {
	private static final UUID ROOT = new UUID(0, 0);
	private final JdbcTemplate jdbc;
	private final ProfileEncryptionService crypto;
	private final ObjectProvider<TcknRegistrationStatus> registrations;
	private final TransactionTemplate transactions;
	private final ProfileCatalogResolver catalogs;

	ProfileRepository(JdbcTemplate jdbc, ProfileEncryptionService crypto,
			ObjectProvider<TcknRegistrationStatus> registrations, PlatformTransactionManager manager,
			ProfileCatalogResolver catalogs) {
		this.catalogs = catalogs;
		this.jdbc = jdbc;
		this.crypto = crypto;
		this.registrations = registrations;
		this.transactions = new TransactionTemplate(manager);
	}

	record Personal(long version, Demographics data) {
		public String toString() { return "Personal[redacted]"; }
	}

	Personal demographics() {
		return authorized(this::loadPersonal);
	}

	record HealthProfile(Personal personal, Snapshot conditions, Snapshot active, Snapshot excipient,
			Snapshot medications) {}

	// One owner and one defensive registration check for the entire read transaction.
	HealthProfile healthProfile() {
		return authorized(owner -> new HealthProfile(loadPersonal(owner), load(owner, Kind.CONDITION),
				load(owner, Kind.ACTIVE), load(owner, Kind.EXCIPIENT), load(owner, Kind.MEDICATION)));
	}

	private Personal loadPersonal(long owner) {
		var rows = jdbc.query("SELECT row_version, sealed_payload FROM patient_health_profile WHERE account_id=?",
				ps -> ps.setLong(1, owner), (rs, i) -> {
					long version = rs.getLong(1);
					return new Personal(version, crypto.open(new Binding(owner, "DEMOGRAPHICS", ROOT, version),
							rs.getBytes(2), Demographics.class));
				});
		return rows.isEmpty() ? new Personal(0, new Demographics(null, null, null, null)) : rows.getFirst();
	}

	Personal saveDemographics(long expected, Demographics data) {
		Objects.requireNonNull(data);
		return authorized(owner -> {
			long next = nextVersion(expected);
			// Authenticate the prior value before replacing it, even for a full PUT.
			if (expected > 0 && loadPersonal(owner).version() != expected) throw new ProfileStorageException(CONFLICT);
			byte[] sealed = crypto.seal(new Binding(owner, "DEMOGRAPHICS", ROOT, next), data);
			String sql = expected == 0
					? "INSERT INTO patient_health_profile (row_version,sealed_payload,account_id) VALUES (?,?,?)"
					: "UPDATE patient_health_profile SET row_version=?,sealed_payload=? WHERE account_id=? AND row_version=?";
			changed(jdbc.update(sql, ps -> {
				ps.setLong(1, next);
				ps.setBytes(2, sealed);
				ps.setLong(3, owner);
				if (expected != 0) ps.setLong(4, expected);
			}));
			return new Personal(next, data);
		});
	}

	Snapshot list(Kind kind) {
		return authorized(owner -> load(owner, kind));
	}

	Snapshot declare(Kind kind, long listVersion, Status status) {
		if (status == null || status == Status.PRESENT) throw new ProfileStorageException(INVALID_STATE);
		return mutate(kind, listVersion, null, 0, null, status);
	}

	Snapshot add(long listVersion, Item item) {
		return mutate(item.kind(), listVersion, null, 0, old -> item, null);
	}

	Snapshot replace(long listVersion, UUID entryId, long entryVersion, Item replacement) {
		return mutate(replacement.kind(), listVersion, Objects.requireNonNull(entryId), entryVersion, old -> replacement, null);
	}

	/** Resolve the real product/unit only after session and stale-write checks, in the write transaction. */
	Snapshot writeMedication(long listVersion, UUID id, long entryVersion, UnaryOperator<Medication> resolve) {
		return mutate(Kind.MEDICATION, listVersion, id, entryVersion, old -> resolve.apply((Medication) old), null);
	}

	Snapshot remove(Kind kind, long listVersion, UUID entryId, long entryVersion) {
		return mutate(kind, listVersion, Objects.requireNonNull(entryId), entryVersion, null, null);
	}

	private Snapshot mutate(Kind kind, long expected, UUID id, long entryVersion, UnaryOperator<Item> change, Status declaration) {
		return authorized(owner -> {
			Snapshot current = load(owner, kind);
			if (current.version() != expected) throw new ProfileStorageException(CONFLICT);
			var entries = new ArrayList<>(current.entries());
			Item previous = null;
			if (id != null) {
				Entry old = entries.stream().filter(e -> e.id().equals(id) && e.version() == entryVersion)
						.findFirst().orElseThrow(() -> new ProfileStorageException(CONFLICT));
				previous = old.item();
				entries.remove(old);
			}
			Item item = change == null ? null : Objects.requireNonNull(change.apply(previous));
			if (item instanceof Medication medication) {
				if (previous instanceof Medication before && (before.catalogId() != medication.catalogId()
						|| before.datasetVersionId() != medication.datasetVersionId())) {
					throw new ProfileStorageException(INVALID_STATE);
				}
				ProfileMedicationService.checkRegimen(entries, medication);
			}
			// Resolve after authorization and both stale-write checks. Never trust caller-supplied
			// coding metadata, and don't require a current publication to delete a historical item.
			Item resolved = item == null || kind == Kind.MEDICATION ? item : catalogs.resolve(kind, item.catalogId());
			Entry replacement = resolved == null ? null : new Entry(id == null ? UUID.randomUUID() : id,
					nextVersion(entryVersion), resolved);
			if (replacement != null) {
				entries.add(replacement);
				// Match the binary CHAR(36) order of the next GET, including after a PUT.
				entries.sort(java.util.Comparator.comparing(e -> e.id().toString()));
			}
			Status status = declaration != null ? declaration : entries.isEmpty() ? Status.NOT_RECORDED : Status.PRESENT;
			Snapshot result = new Snapshot(kind, nextVersion(expected), status, entries);
			// Finish cryptographic work before the first profile write.
			byte[] payload = replacement == null ? null : crypto.seal(entryBinding(owner, kind, replacement.id(),
					replacement.version()), replacement.item());
			saveManifest(owner, result, expected);
			if (replacement != null) {
				saveEntry(owner, kind, replacement, entryVersion, payload);
			}
			else if (id != null) {
				changed(jdbc.update("DELETE FROM patient_profile_entry WHERE account_id=? AND list_kind=? AND entry_id=? AND row_version=?",
						ps -> {
							scope(ps, 1, owner, kind);
							ps.setString(3, id.toString());
							ps.setLong(4, entryVersion);
						}));
			}
			return result;
		});
	}

	private Snapshot load(long owner, Kind kind) {
		var states = jdbc.query("SELECT row_version,sealed_payload FROM patient_profile_list_state WHERE account_id=? AND list_kind=?",
				ps -> scope(ps, 1, owner, kind), (rs, i) -> {
					long version = rs.getLong(1);
					return new State(version, crypto.open(listBinding(owner, kind, version), rs.getBytes(2), Manifest.class));
				});
		if (states.isEmpty()) return new Snapshot(kind, 0, Status.NOT_RECORDED, List.of());
		State state = states.getFirst();
		var entries = jdbc.query("""
				SELECT entry_id,row_version,sealed_payload FROM patient_profile_entry
				WHERE account_id=? AND list_kind=? ORDER BY entry_id
				""", ps -> scope(ps, 1, owner, kind), (rs, i) -> {
			UUID id = storedId(rs.getString(1));
			long version = rs.getLong(2);
			return new Entry(id, version, crypto.open(entryBinding(owner, kind, id, version), rs.getBytes(3), kind.type));
		});
		try {
			Snapshot snapshot = new Snapshot(kind, state.version(), state.manifest().status(), entries);
			snapshot.verify(state.manifest());
			return snapshot;
		}
		catch (ProfileStorageException inconsistent) {
			// A broken stored manifest is never a conflict caused by the client's edit.
			throw new ProfileStorageException(ProfileStorageException.Reason.CORRUPT);
		}
	}

	private static UUID storedId(String text) {
		try {
			UUID id = UUID.fromString(text);
			if (id.toString().equals(text)) return id;
		}
		catch (IllegalArgumentException | NullPointerException malformed) {
			// Don't propagate the driver's value or the UUID parser message.
		}
		throw new ProfileStorageException(CORRUPT);
	}

	private record State(long version, Manifest manifest) {}

	private void saveManifest(long owner, Snapshot result, long expected) {
		byte[] sealed = crypto.seal(listBinding(owner, result.kind(), result.version()), result.manifest());
		String sql = expected == 0
				? "INSERT INTO patient_profile_list_state (row_version,sealed_payload,account_id,list_kind) VALUES (?,?,?,?)"
				: "UPDATE patient_profile_list_state SET row_version=?,sealed_payload=? WHERE account_id=? AND list_kind=? AND row_version=?";
		changed(jdbc.update(sql, ps -> {
			ps.setLong(1, result.version());
			ps.setBytes(2, sealed);
			scope(ps, 3, owner, result.kind());
			if (expected != 0) ps.setLong(5, expected);
		}));
	}

	private void saveEntry(long owner, Kind kind, Entry entry, long expected, byte[] sealed) {
		String sql = expected == 0
				? "INSERT INTO patient_profile_entry (row_version,sealed_payload,account_id,list_kind,entry_id) VALUES (?,?,?,?,?)"
				: "UPDATE patient_profile_entry SET row_version=?,sealed_payload=? WHERE account_id=? AND list_kind=? AND entry_id=? AND row_version=?";
		changed(jdbc.update(sql, ps -> {
			ps.setLong(1, entry.version());
			ps.setBytes(2, sealed);
			scope(ps, 3, owner, kind);
			ps.setString(5, entry.id().toString());
			if (expected != 0) ps.setLong(6, expected);
		}));
	}

	private static Binding listBinding(long owner, Kind kind, long version) {
		return new Binding(owner, "LIST/" + kind.name(), ROOT, version);
	}

	private static Binding entryBinding(long owner, Kind kind, UUID id, long version) {
		return new Binding(owner, "ENTRY/" + kind.name(), id, version);
	}

	private static void scope(PreparedStatement ps, int offset, long owner, Kind kind) throws SQLException {
		ps.setLong(offset, owner);
		ps.setString(offset + 1, kind.name());
	}

	private static long nextVersion(long expected) {
		if (expected < 0 || expected == Long.MAX_VALUE) throw new ProfileStorageException(CONFLICT);
		return expected + 1;
	}

	private static void changed(int count) {
		if (count != 1) throw new ProfileStorageException(CONFLICT);
	}

	private <T> T authorized(LongFunction<T> work) {
		try {
			var auth = SecurityContextHolder.getContext().getAuthentication();
			long owner = ProfileAccount.id(auth).orElseThrow(() -> new ProfileStorageException(DENIED));
			if (auth.getAuthorities().stream().noneMatch(a -> "ROLE_PATIENT".equals(a.getAuthority()))) {
				throw new ProfileStorageException(DENIED);
			}
			var registration = ProfileConfiguration.soleProvider(registrations);
			if (registration == null || !registration.isRegistered(owner)) throw new ProfileStorageException(DENIED);
			crypto.requireProvider();
			return transactions.execute(tx -> {
				try {
					return work.apply(owner);
				}
				catch (ProfileStorageException safe) {
					throw safe;
				}
				catch (org.springframework.dao.DuplicateKeyException collision) {
					throw new ProfileStorageException(CONFLICT);
				}
				catch (RuntimeException failure) {
					// Sanitize before TransactionTemplate can log a rollback exception.
					throw new ProfileStorageException(UNAVAILABLE);
				}
			});
		}
		catch (ProfileStorageException safe) {
			throw safe;
		}
		catch (RuntimeException failure) {
			throw new ProfileStorageException(UNAVAILABLE);
		}
	}
}
