package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileJsonFields.BIRTH_DATE;
import static com.pharmassist.backend.profile.ProfileJsonFields.BREASTFEEDING;
import static com.pharmassist.backend.profile.ProfileJsonFields.PREGNANT;
import static com.pharmassist.backend.profile.ProfileJsonFields.SEX;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Parses the {@code PUT /api/v1/profile/demographics} body (SCRUM-133 design). Every field may be
 * {@code null}, meaning "not recorded".
 *
 * <p>Open product decisions are not encoded here: the allowed {@code sex} values (K11) are supplied by the
 * caller, and no rule links sex, pregnancy, breastfeeding or age (K12, K13, K14). The time zone that decides
 * "today" is not fixed here either: it comes with the caller's {@link Clock}.
 */
final class DemographicsInput {

	static final Set<String> FIELDS = Set.of(BIRTH_DATE, SEX, PREGNANT, BREASTFEEDING);
	private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd")
			.withResolverStyle(ResolverStyle.STRICT);

	record Demographics(LocalDate birthDate, String sex, Boolean pregnant, Boolean breastfeeding) {
		@Override
		public String toString() {
			return "Demographics[redacted]";
		}
	}

	private DemographicsInput() {
	}

	/**
	 * @param clock gives the current date in its zone; the birth date may not be after it
	 * @param allowedSexValues the K11 values, matched exactly; must not be empty
	 */
	static Demographics parse(Map<String, Object> body, Clock clock, Set<String> allowedSexValues) {
		Objects.requireNonNull(clock, "clock");
		if (allowedSexValues == null || allowedSexValues.isEmpty()) {
			throw new IllegalArgumentException("The allowed sex values (K11) must be supplied");
		}
		return parseWithPolicy(body, clock, allowedSexValues::contains);
	}

	static Demographics parseWithPolicy(Map<String, Object> body, Clock clock, Predicate<String> permitted) {
		ProfileInput.requireExactly(body, FIELDS);
		LocalDate birthDate = birthDate(body, clock);
		String sex = ProfileInput.optionalText(body, SEX);
		if (sex != null && !permitted.test(sex)) {
			throw new ProfileInputException(ProfileError.VALUE_NOT_ALLOWED, SEX);
		}
		return new Demographics(birthDate, sex, ProfileInput.optionalBoolean(body, PREGNANT),
				ProfileInput.optionalBoolean(body, BREASTFEEDING));
	}

	private static LocalDate birthDate(Map<String, Object> body, Clock clock) {
		String text = ProfileInput.optionalText(body, BIRTH_DATE);
		if (text == null) {
			return null;
		}
		LocalDate date;
		try {
			date = LocalDate.parse(text, ISO_DATE);
		}
		catch (DateTimeParseException invalid) {
			// Not chained: the parse message quotes the submitted text.
			throw new ProfileInputException(ProfileError.BIRTH_DATE_INVALID, BIRTH_DATE);
		}
		if (!ProfileStorageLimits.fitsDateColumn(date)) {
			throw new ProfileInputException(ProfileError.BIRTH_DATE_INVALID, BIRTH_DATE);
		}
		if (date.isAfter(LocalDate.now(clock))) {
			throw new ProfileInputException(ProfileError.BIRTH_DATE_INVALID, BIRTH_DATE);
		}
		return date;
	}
}
