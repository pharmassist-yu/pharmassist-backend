package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileRecords.*;
import static com.pharmassist.backend.profile.ProfileStorageException.Reason.*;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import com.pharmassist.backend.medication.ActiveIngredientCatalog;
import com.pharmassist.backend.medication.ConditionCatalog;
import com.pharmassist.backend.medication.ExcipientCatalog;

/** Resolve only new selections. An unavailable catalog must never silently erase an old selection. */
@Component
final class ProfileCatalogResolver {
	private final ObjectProvider<ConditionCatalog> conditions;
	private final ObjectProvider<ExcipientCatalog> excipients;
	private final ActiveIngredientCatalog ingredients;

	ProfileCatalogResolver(ObjectProvider<ConditionCatalog> conditions, ObjectProvider<ExcipientCatalog> excipients,
			ActiveIngredientCatalog ingredients) {
		this.conditions = conditions;
		this.excipients = excipients;
		this.ingredients = ingredients;
	}

	Item resolve(Kind kind, long id) {
		if (id <= 0) throw new ProfileStorageException(INVALID_REFERENCE);
		return switch (kind) {
			case CONDITION -> {
				var category = external(() -> require(conditions).find(id, ConditionCatalog.RELEASE, ConditionCatalog.LANGUAGE))
						.filter(row -> row.allowsSelection(id))
						.orElseThrow(() -> new ProfileStorageException(INVALID_REFERENCE));
				yield new Condition(id, category.release(), category.code(), category.title());
			}
			case ACTIVE -> {
				if (!ingredients.contains(id)) throw new ProfileStorageException(INVALID_REFERENCE);
				yield new ActiveAllergy(id);
			}
			case EXCIPIENT -> {
				if (!external(() -> require(excipients).isSelectable(id))) throw new ProfileStorageException(INVALID_REFERENCE);
				yield new ExcipientAllergy(id);
			}
			case MEDICATION -> throw new ProfileStorageException(INVALID_STATE);
		};
	}

	/** FR-1.4 options from the reviewed active ingredient table. */
	java.util.List<ActiveIngredientCatalog.Ingredient> activeIngredients() {
		return ingredients.list();
	}

	/** FR-1.4 options from the approved excipient dictionary. */
	java.util.List<ExcipientCatalog.Option> excipients() {
		return external(() -> require(excipients).options());
	}

	/** FR-1.4 search: case-insensitive (Turkish locale) substring match on the dictionary name. */
	java.util.List<ExcipientCatalog.Option> excipients(String query) {
		String needle = query(query).toLowerCase(TURKISH);
		return excipients().stream().filter(o -> java.text.Normalizer.normalize(o.name(), java.text.Normalizer.Form.NFC)
				.toLowerCase(TURKISH).contains(needle)).toList();
	}

	private static final java.util.Locale TURKISH = java.util.Locale.forLanguageTag("tr");

	private static String query(String query) {
		String text = query == null ? "" : java.text.Normalizer.normalize(query.strip(), java.text.Normalizer.Form.NFC);
		int length = text.codePointCount(0, text.length());
		if (length < 2 || length > 100 || text.chars().anyMatch(Character::isISOControl)) {
			throw new ProfileInputException(ProfileError.INVALID_REQUEST, "q");
		}
		return text;
	}

	/** FR-1.3 candidates. Normalised query of 2-100 characters; selection is revalidated on write. */
	java.util.List<ConditionCatalog.Option> conditions(String query) {
		String text = query(query);
		return external(() -> require(conditions).search(text));
	}

	// A source outage is a 503, never a 500 or an empty result that could look like "not found".
	private static <R> R external(java.util.function.Supplier<R> call) {
		try {
			return call.get();
		}
		catch (ProfileStorageException | ProfileInputException known) {
			throw known;
		}
		catch (RuntimeException outage) {
			throw new ProfileStorageException(CATALOG_UNAVAILABLE);
		}
	}

	private static <T> T require(ObjectProvider<T> source) {
		T adapter = ProfileConfiguration.soleProvider(source);
		if (adapter == null) throw new ProfileStorageException(CATALOG_UNAVAILABLE);
		return adapter;
	}
}
