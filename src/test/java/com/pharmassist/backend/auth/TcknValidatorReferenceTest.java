package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Random;

import org.junit.jupiter.api.Test;

/** SCRUM-150 (V-cases): {@link TcknValidator} against an independent reference. No database needed. */
class TcknValidatorReferenceTest {

	@Test
	void validatorAgreesWithAnIndependentReferenceOnRandomInput() {
		Random random = new Random(150);
		int accepted = 0;
		for (int i = 0; i < 20000; i++) {
			StringBuilder candidate = new StringBuilder();
			for (int j = 0; j < 11; j++) {
				candidate.append(random.nextInt(10));
			}
			String value = candidate.toString();
			boolean expected = referenceIsValid(value);
			assertThat(TcknValidator.isValid(value)).as(TcknAcceptanceHttpTest.mask(value)).isEqualTo(expected);
			if (expected) {
				accepted++;
			}
		}
		assertThat(accepted).as("random sample must contain valid values").isGreaterThan(100);
		assertThat(TcknValidator.isValid(TcknAcceptanceHttpTest.valid("123456789"))).isTrue();
	}

	private static boolean referenceIsValid(String v) {
		if (!v.matches("[1-9][0-9]{10}")) {
			return false;
		}
		int[] d = v.chars().map(c -> c - '0').toArray();
		int tenth = Math.floorMod(7 * (d[0] + d[2] + d[4] + d[6] + d[8]) - (d[1] + d[3] + d[5] + d[7]), 10);
		int eleventh = 0;
		for (int i = 0; i < 10; i++) {
			eleventh += d[i];
		}
		return d[9] == tenth && d[10] == eleventh % 10;
	}

}
