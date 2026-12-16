package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileRecords.*;
import static com.pharmassist.backend.profile.ProfileStorageException.Reason.*;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.pharmassist.backend.medication.ProfileMedicationCatalog;
import com.pharmassist.backend.profile.MedicationInput.*;

/** Technical representation limits only. No clinical dose ceiling, conversion or recommendation. */
@Service
class ProfileMedicationService {
	private static final Limits TECHNICAL = new Limits(new BigDecimal("9999999.999"), Integer.MAX_VALUE,
			Arrays.stream(IntervalUnit.values()).collect(Collectors.toMap(unit -> unit,
					unit -> new IntervalRule(Integer.MAX_VALUE, false))));
	private final ProfileRepository profiles;
	private final ProfileMedicationCatalog catalog;

	ProfileMedicationService(ProfileRepository profiles, ProfileMedicationCatalog catalog) {
		this.profiles = profiles;
		this.catalog = catalog;
	}

	List<ProfileMedicationCatalog.Unit> units() {
		return catalog.units();
	}

	Snapshot add(long version, Map<String, Object> body) {
		var selection = MedicationInput.newMedication(body, TECHNICAL);
		return profiles.writeMedication(version, null, 0, old -> {
			var product = catalog.product(selection.medicationId())
					.filter(p -> p.medicationId() == selection.medicationId() && p.datasetVersionId() > 0
							&& p.productName() != null && !p.productName().isBlank())
					.orElseThrow(() -> new ProfileStorageException(INVALID_PRODUCT));
			return new Medication(product.medicationId(), product.datasetVersionId(), selection.dosage(),
					product.productName(), unitCode(selection.dosage()));
		});
	}

	Snapshot update(long version, UUID id, long entryVersion, Map<String, Object> body) {
		Dosage dosage = MedicationInput.dosage(body, TECHNICAL);
		// Only replace the regimen. Never silently select a newer product or dataset.
		return profiles.writeMedication(version, java.util.Objects.requireNonNull(id), entryVersion, old -> {
			String code = unitCode(dosage);
			// A reused ID must not silently change the meaning of the dose on a frequency edit.
			if (old.dosage().doseUnitId() == dosage.doseUnitId() && old.doseUnitCode() != null
					&& !old.doseUnitCode().equals(code)) {
				throw new ProfileStorageException(INVALID_UNIT);
			}
			return new Medication(old.catalogId(), old.datasetVersionId(), dosage, old.productName(), code);
		});
	}

	private String unitCode(Dosage dosage) {
		return catalog.unit(dosage.doseUnitId()).filter(u -> u.doseUnitId() == dosage.doseUnitId())
				.map(ProfileMedicationCatalog.Unit::code).filter(code -> !code.isBlank())
				.orElseThrow(() -> new ProfileStorageException(INVALID_UNIT));
	}

	/** Temporary K9 policy for writes only. Existing records remain readable and removable. */
	static void checkRegimen(List<Entry> remaining, Medication candidate) {
		if (remaining.stream().anyMatch(e -> e.item().catalogId() == candidate.catalogId())) {
			throw new ProfileStorageException(DUPLICATE);
		}
	}
}
