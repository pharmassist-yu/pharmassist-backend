package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** SCRUM-133: until S6-03, no account counts as TCKN-registered. */
class FailClosedTcknRegistrationStatusTest {

	@Test
	void neverAnswersTrue() {
		TcknRegistrationStatus status = new FailClosedTcknRegistrationStatus();
		for (long id : new long[] { 1, 7, Long.MAX_VALUE, 0, -1 }) {
			assertThat(status.isRegistered(id)).isFalse();
		}
	}
}
