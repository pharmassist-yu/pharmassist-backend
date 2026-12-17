package com.pharmassist.backend.profile;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;

import static com.pharmassist.backend.profile.ProfileRecords.*;

/** Patient list use cases. The requested list fixes the namespace of both entry and catalog IDs. */
@Service
class ProfileListService {
	private final ProfileRepository profiles;

	ProfileListService(ProfileRepository profiles) {
		this.profiles = profiles;
	}

	Snapshot list(Kind kind) {
		return profiles.list(supported(kind));
	}

	Snapshot add(Kind kind, long listVersion, Map<String, Object> body) {
		return profiles.add(listVersion, selection(kind, body));
	}

	Snapshot update(Kind kind, long listVersion, UUID entryId, long entryVersion, Map<String, Object> body) {
		return profiles.replace(listVersion, entryId, entryVersion, selection(kind, body));
	}

	Snapshot delete(Kind kind, long listVersion, UUID entryId, long entryVersion) {
		return profiles.remove(supported(kind), listVersion, entryId, entryVersion);
	}

	Snapshot declare(Kind kind, long listVersion, Status status) {
		return profiles.declare(supported(kind), listVersion, status);
	}

	private static Kind supported(Kind kind) {
		if (kind == null) throw new ProfileInputException(ProfileError.INVALID_REQUEST);
		return kind;
	}

	private static Item selection(Kind kind, Map<String, Object> body) {
		if (kind == Kind.MEDICATION) throw new ProfileInputException(ProfileError.INVALID_REQUEST);
		if (supported(kind) == Kind.CONDITION) return new Condition(ListItemInput.condition(body));
		// Preserve the original active-only input for callers already scoped to ACTIVE.
		if (kind == Kind.ACTIVE && body != null && body.keySet().equals(ListItemInput.ALLERGY_FIELDS)) {
			return new ActiveAllergy(ListItemInput.allergy(body));
		}
		String field = kind == Kind.ACTIVE ? "activeIngredientId" : "excipientId";
		ProfileInput.requireExactly(body, Set.of("type", field));
		if (!kind.name().equals(ProfileInput.optionalText(body, "type"))) {
			throw new ProfileInputException(ProfileError.VALUE_NOT_ALLOWED, "type");
		}
		long id = ProfileInput.requiredId(body, field);
		return kind == Kind.ACTIVE ? new ActiveAllergy(id) : new ExcipientAllergy(id);
	}
}
