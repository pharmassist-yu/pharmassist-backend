package com.pharmassist.backend.auth;

/**
 * Whether a patient account has a registered TCKN; the health profile is closed to patients without one. In the
 * auth module, which owns TCKN data (SCRUM-133 design, "TCKN kontrolü ve modül bağımlılığı").
 * {@link TcknRepository} owns the lookup. Only a positive result permits access.
 * Callers must deny access on missing, ambiguous or failed lookups.
 */
public interface TcknRegistrationStatus {

	boolean isRegistered(long accountId);
}
