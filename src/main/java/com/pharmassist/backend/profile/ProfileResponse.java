package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileRecords.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Explicit wire projection: no persistence records, owner identifiers or cryptographic metadata. */
record ProfileResponse(Personal demographics, Items conditions, Allergies allergies, Items medications) {
	@Override public String toString() { return "Profile[redacted]"; }

	record Personal(long version, LocalDate birthDate, Integer age, String sex, Boolean pregnant, Boolean breastfeeding) {
		static Personal from(ProfileDemographicsService.View view) {
			var d = view.demographics();
			return new Personal(view.version(), d.birthDate(), view.age(), d.sex(), d.pregnant(), d.breastfeeding());
		}
		@Override public String toString() { return "Personal[redacted]"; }
	}

	record Allergies(Items active, Items excipient) {
		@Override public String toString() { return "Allergies[redacted]"; }
	}

	record Items(long version, Status status, List<Row> items) {
		static Items from(Snapshot snapshot) {
			return new Items(snapshot.version(), snapshot.status(), snapshot.entries().stream().map(Row::from).toList());
		}
		@Override public String toString() { return "Items[redacted]"; }
	}

	sealed interface Row {
		static Row from(Entry entry) {
			UUID id = entry.id();
			long revision = entry.version();
			return switch (entry.item()) {
				case Condition c -> new ConditionRow(id, revision, c.catalogId(), c.release(), c.code(), c.title(),
						c.release() == null ? null : com.pharmassist.backend.medication.ConditionCatalog.uri(c.catalogId(), c.release()));
				case ActiveAllergy a -> new ActiveRow(id, revision, a.kind(), a.catalogId());
				case ExcipientAllergy e -> new ExcipientRow(id, revision, e.kind(), e.catalogId());
				case Medication m -> {
					var dose = m.dosage();
					yield new MedicationRow(id, revision, m.catalogId(), m.datasetVersionId(), m.productName(),
							dose.doseValue(), dose.doseUnitId(), m.doseUnitCode(), dose.frequencyType(),
							dose.doseCount(), dose.intervalValue(), dose.intervalUnit());
				}
			};
		}
	}

	record ConditionRow(UUID entryId, long version, long conditionId, String catalogRelease, String code,
			String title, String uri) implements Row {
		@Override public String toString() { return "Condition[redacted]"; }
	}
	record ActiveRow(UUID entryId, long version, Kind type, long activeIngredientId) implements Row {
		@Override public String toString() { return "Active[redacted]"; }
	}
	record ExcipientRow(UUID entryId, long version, Kind type, long excipientId) implements Row {
		@Override public String toString() { return "Excipient[redacted]"; }
	}
	record MedicationRow(UUID entryId, long version, long medicationId, long datasetVersionId, String productName,
			BigDecimal doseValue, long doseUnitId, String doseUnitCode, MedicationInput.FrequencyType frequencyType,
			Integer doseCount, Integer intervalValue, MedicationInput.IntervalUnit intervalUnit) implements Row {
		@Override public String toString() { return "Medication[redacted]"; }
	}
}
