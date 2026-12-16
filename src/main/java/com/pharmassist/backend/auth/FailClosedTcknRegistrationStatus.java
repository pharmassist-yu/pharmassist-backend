package com.pharmassist.backend.auth;

/** Deny-only implementation. Never register alongside the SCRUM-130 repository. */
final class FailClosedTcknRegistrationStatus implements TcknRegistrationStatus {

	@Override
	public boolean isRegistered(long accountId) {
		return false;
	}
}
