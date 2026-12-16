package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileStorageException.Reason.*;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import com.pharmassist.backend.profile.MedicationInput.Dosage;
import com.pharmassist.backend.profile.MedicationInput.FrequencyType;

/** Internal persistence types. Catalog references are resolved by the caller, never inferred from names. */
final class ProfileRecords {
	private ProfileRecords() {}

	enum Kind {
		CONDITION(Condition.class), ACTIVE(ActiveAllergy.class), EXCIPIENT(ExcipientAllergy.class),
		MEDICATION(Medication.class);

		final Class<? extends Item> type;
		Kind(Class<? extends Item> type) { this.type = type; }
	}

	enum Status { NOT_RECORDED, NONE_REPORTED, PRESENT }

	sealed interface Item permits Condition, ActiveAllergy, ExcipientAllergy, Medication {
		Kind kind();
		long catalogId();
	}

	/** Legacy ID-only payloads remain readable, without inventing a release for them. */
	/** title is WHO's published Turkish title; null for selections saved before it was stored. */
	record Condition(long catalogId, String release, String code, String title) implements Item {
		Condition(long catalogId) { this(catalogId, null, null, null); }
		Condition(long catalogId, String release, String code) { this(catalogId, release, code, null); }
		Condition {
			positive(catalogId);
			if ((release == null) != (code == null)) throw new ProfileStorageException(INVALID_STATE);
		}
		public Kind kind() { return Kind.CONDITION; }
		public String toString() { return "[redacted]"; }
	}

	record ActiveAllergy(long catalogId) implements Item {
		ActiveAllergy { positive(catalogId); }
		public Kind kind() { return Kind.ACTIVE; }
		public String toString() { return "[redacted]"; }
	}

	record ExcipientAllergy(long catalogId) implements Item {
		ExcipientAllergy { positive(catalogId); }
		public Kind kind() { return Kind.EXCIPIENT; }
		public String toString() { return "[redacted]"; }
	}

	/** Preserve the exact product snapshot. Clinical limits remain with MedicationInput. */
	record Medication(long catalogId, long datasetVersionId, Dosage dosage, String productName, String doseUnitCode) implements Item {
		// Phase 1 payloads did not include display snapshots. Do not guess them.
		Medication(long catalogId, long datasetVersionId, Dosage dosage) {
			this(catalogId, datasetVersionId, dosage, null, null);
		}
		Medication {
			positive(catalogId);
			positive(datasetVersionId);
			Objects.requireNonNull(dosage);
			positive(dosage.doseUnitId());
			var value = dosage.doseValue();
			if (value.signum() <= 0 || !ProfileStorageLimits.fitsDoseIntegerDigits(value)
					|| !ProfileStorageLimits.fitsDoseScale(value.stripTrailingZeros()) || dosage.frequencyType() == null) {
				throw new ProfileStorageException(INVALID_STATE);
			}
			boolean empty = dosage.doseCount() == null && dosage.intervalValue() == null && dosage.intervalUnit() == null;
			if (!empty || dosage.frequencyType() == FrequencyType.REGULAR) {
				if (dosage.doseCount() == null || dosage.intervalValue() == null || dosage.intervalUnit() == null
						|| dosage.doseCount() <= 0 || dosage.intervalValue() <= 0) {
					throw new ProfileStorageException(INVALID_STATE);
				}
			}
		}
		public Kind kind() { return Kind.MEDICATION; }
		public String toString() { return "[redacted]"; }
	}

	record Entry(UUID id, long version, Item item) {
		Entry {
			Objects.requireNonNull(id);
			Objects.requireNonNull(item);
			positive(version);
		}
		public String toString() { return "Entry[redacted]"; }
	}

	/** Authenticate the set of member IDs and versions, including deletions, with the list state. */
	record Manifest(Status status, Map<UUID, Long> members) {
		Manifest {
			members = Map.copyOf(members);
			if (status == null || (status == Status.PRESENT) == members.isEmpty()) {
				throw new ProfileStorageException(INVALID_STATE);
			}
		}
		public String toString() { return "Manifest[redacted]"; }
	}

	record Snapshot(Kind kind, long version, Status status, List<Entry> entries) {
		Snapshot {
			entries = List.copyOf(entries);
			if (entries.stream().anyMatch(e -> e.item().kind() != kind)) throw new ProfileStorageException(INVALID_STATE);
			if (kind != Kind.MEDICATION && entries.stream().map(e -> e.item().catalogId()).distinct().count() != entries.size()) {
				throw new ProfileStorageException(DUPLICATE);
			}
			if (status == null || (status == Status.PRESENT) == entries.isEmpty()) {
				throw new ProfileStorageException(INVALID_STATE);
			}
		}

		Manifest manifest() {
			return new Manifest(status, entries.stream().collect(Collectors.toMap(Entry::id, Entry::version)));
		}

		void verify(Manifest stored) {
			if (!manifest().equals(stored)) throw new ProfileStorageException(CORRUPT);
		}

		public String toString() { return "Snapshot[redacted]"; }
	}

	private static void positive(long number) {
		if (number <= 0) throw new ProfileStorageException(INVALID_STATE);
	}
}
