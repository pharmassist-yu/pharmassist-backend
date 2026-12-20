package com.pharmassist.backend.profile;

import java.math.BigInteger;
import java.util.Map;
import java.util.Set;

/**
 * Shared parsing rules for health profile request bodies, decoded as a JSON map.
 *
 * <p>Every documented field must be present, with {@code null} where a value may be empty: the writes replace
 * a whole record, so an absent field is never read as "clear this value". Any other field is rejected, never
 * ignored. Values must already have the JSON type the field expects; nothing is converted from text.
 */
final class ProfileInput {

	private ProfileInput() {
	}

	static void requireExactly(Map<String, Object> body, Set<String> fields) {
		if (body == null || !fields.containsAll(body.keySet())) {
			throw new ProfileInputException(ProfileError.INVALID_REQUEST);
		}
		for (String field : fields) {
			if (!body.containsKey(field)) {
				throw new ProfileInputException(ProfileError.INVALID_REQUEST, field);
			}
		}
	}

	/** A catalog or record id: a positive whole JSON number. Whether it exists is checked against the database. */
	static long requiredId(Map<String, Object> body, String field) {
		Long value = wholeNumber(body.get(field));
		if (value == null || value <= 0) {
			throw new ProfileInputException(ProfileError.INVALID_REQUEST, field);
		}
		return value;
	}

	static Boolean optionalBoolean(Map<String, Object> body, String field) {
		Object value = body.get(field);
		if (value == null || value instanceof Boolean) {
			return (Boolean) value;
		}
		throw new ProfileInputException(ProfileError.INVALID_REQUEST, field);
	}

	static String optionalText(Map<String, Object> body, String field) {
		Object value = body.get(field);
		if (value == null || value instanceof String) {
			return (String) value;
		}
		throw new ProfileInputException(ProfileError.INVALID_REQUEST, field);
	}

	/** A whole JSON number of any size that fits a {@code long}; range rules are applied by the caller. */
	static Long optionalWholeNumber(Map<String, Object> body, String field) {
		Object value = body.get(field);
		if (value == null) {
			return null;
		}
		Long number = wholeNumber(value);
		if (number == null) {
			throw new ProfileInputException(ProfileError.INVALID_REQUEST, field);
		}
		return number;
	}

	/** Matches the constant name exactly: no trimming or case folding. */
	static <E extends Enum<E>> E optionalConstant(Map<String, Object> body, String field, Class<E> type) {
		String text = optionalText(body, field);
		if (text == null) {
			return null;
		}
		for (E constant : type.getEnumConstants()) {
			if (constant.name().equals(text)) {
				return constant;
			}
		}
		throw new ProfileInputException(ProfileError.VALUE_NOT_ALLOWED, field);
	}

	private static Long wholeNumber(Object value) {
		if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
			return ((Number) value).longValue();
		}
		if (value instanceof BigInteger big && big.bitLength() < Long.SIZE) {
			return big.longValue();
		}
		return null;
	}
}
