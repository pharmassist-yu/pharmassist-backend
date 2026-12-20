package com.pharmassist.backend.profile;

/** Fixed internal reasons only. Never retain driver, KMS or deserializer messages or causes. */
final class ProfileStorageException extends RuntimeException {
	enum Reason { DENIED, UNAVAILABLE, CORRUPT, CONFLICT, DUPLICATE, INVALID_STATE,
		INVALID_REFERENCE, INVALID_PRODUCT, INVALID_UNIT, CATALOG_UNAVAILABLE, POLICY_UNAVAILABLE }

	final Reason reason;

	ProfileStorageException(Reason reason) {
		super(reason.name(), null, false, false);
		this.reason = reason;
	}
}
