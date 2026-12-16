package com.pharmassist.backend.profile;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Technical representation limits retained for compatibility after moving to encrypted records.
 * Date and dose validation runs in the application before sealing the payload.
 */
final class ProfileStorageLimits {

	/** Lower end of the range MySQL documents as supported for {@code DATE}. */
	static final LocalDate EARLIEST_DATE = LocalDate.of(1000, 1, 1);
	/** The API permits at most 3 decimal places and 7 integer digits. */
	static final int DOSE_SCALE = 3;
	static final int DOSE_INTEGER_DIGITS = 7;

	private ProfileStorageLimits() {
	}

	static boolean fitsDateColumn(LocalDate date) {
		return !date.isBefore(EARLIEST_DATE);
	}

	/** @param dose a value with trailing zeros stripped */
	static boolean fitsDoseScale(BigDecimal dose) {
		return dose.scale() <= DOSE_SCALE;
	}

	/** Integer width is invariant under stripping zeros. Widen before subtracting a negative scale. */
	static boolean fitsDoseIntegerDigits(BigDecimal dose) {
		return (long) dose.precision() - dose.scale() <= DOSE_INTEGER_DIGITS;
	}
}
