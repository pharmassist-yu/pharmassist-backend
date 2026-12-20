package com.pharmassist.backend.medication;

import java.util.List;
import java.util.Optional;

/**
 * Read port for the WHO ICD-11 MMS classification. No ICD-10 conversion and no local edits:
 * codes, titles and URIs are kept exactly as WHO publishes them (CC BY-ND 3.0 IGO).
 * Empty means absent. An unavailable or unauthorised source must throw.
 */
public interface ConditionCatalog {
	String MMS = "http://id.who.int/icd/release/11/mms";
	// WHO release reviewed for this integration (Turkish is published for 2026-01).
	String RELEASE = "2026-01";
	String LANGUAGE = "tr";
	String ATTRIBUTION = "International Classification of Diseases, Eleventh Revision (ICD-11), World Health Organization (WHO) 2019";

	Optional<Category> find(long conditionId, String release, String language);

	/** Selectable candidates for free text, in WHO's ranking. Selection is rechecked with {@link #find}. */
	default List<Option> search(String query) {
		throw new IllegalStateException("Condition search is not available");
	}

	/** Linearization URI of a category entity in the reviewed release. */
	static String uri(long conditionId, String release) {
		return "http://id.who.int/icd/release/11/" + release + "/mms/" + conditionId;
	}

	record Option(long conditionId, String code, String title) {
		@Override public String toString() { return "Option[redacted]"; }
	}

	record Category(long conditionId, String system, String release, String language,
			String code, String classKind, boolean stemCode, boolean published, boolean selectable, String title) {

		public Category(long conditionId, String system, String release, String language,
				String code, String classKind, boolean stemCode, boolean published, boolean selectable) {
			this(conditionId, system, release, language, code, classKind, stemCode, published, selectable, null);
		}

		public boolean allowsSelection(long requestedId) {
			return requestedId > 0 && requestedId == conditionId && MMS.equals(system)
					&& RELEASE.equals(release) && LANGUAGE.equals(language)
					&& published && selectable && stemCode && "category".equals(classKind)
					&& code != null && !code.isBlank() && !code.regionMatches(true, 0, "X", 0, 1)
					&& code.matches("[A-Z0-9]+(?:\\.[A-Z0-9]+)?");
		}

		@Override public String toString() { return "Category[redacted]"; }
	}
}
