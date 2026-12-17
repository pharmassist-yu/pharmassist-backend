package com.pharmassist.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** SCRUM-133: demographics body parsing; no K11-K14 product rule is assumed. */
class DemographicsInputTest {

	private static final LocalDate TODAY = LocalDate.of(2026, 12, 15);
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-15T12:00:00Z"), ZoneOffset.UTC);
	/** Test fixture only: the real values are product decision K11. */
	private static final Set<String> SEX_VALUES = Set.of("FEMALE", "MALE");

	@Test
	void parsesAFullBody() {
		var demographics = parse(body("1990-04-02", "FEMALE", false, null));
		assertThat(demographics.birthDate()).isEqualTo(LocalDate.of(1990, 4, 2));
		assertThat(demographics.sex()).isEqualTo("FEMALE");
		assertThat(demographics.pregnant()).isFalse();
		assertThat(demographics.breastfeeding()).isNull();
	}

	@Test
	void everyFieldMayBeNullMeaningNotRecorded() {
		var demographics = parse(body(null, null, null, null));
		assertThat(demographics.birthDate()).isNull();
		assertThat(demographics.sex()).isNull();
		assertThat(demographics.pregnant()).isNull();
		assertThat(demographics.breastfeeding()).isNull();
	}

	@Test
	void noCrossFieldRuleIsAppliedWhileK12ToK14AreOpen() {
		// Pregnancy with any allowed sex and any age is accepted here; those rules are open product decisions.
		assertThat(parse(body("2020-01-01", "MALE", true, true))).isNotNull();
	}

	@Test
	void birthDateMayBeTodayButNotTomorrow() {
		assertThat(parse(body("2026-12-15", null, null, null)).birthDate()).isEqualTo(TODAY);
		assertRejected(body("2026-12-16", null, null, null), ProfileError.BIRTH_DATE_INVALID, "birthDate");
	}

	@Test
	void todayIsTakenFromTheClockZone() {
		// 22:30 UTC on 15 December is already 16 December at UTC+3; no zone is assumed by the parser.
		Instant lateEvening = Instant.parse("2026-12-15T22:30:00Z");
		Map<String, Object> tomorrowInUtc = body("2026-12-16", null, null, null);
		assertThatThrownBy(() -> DemographicsInput.parse(tomorrowInUtc, Clock.fixed(lateEvening, ZoneOffset.UTC),
				SEX_VALUES)).isInstanceOf(ProfileInputException.class);
		assertThat(DemographicsInput.parse(tomorrowInUtc, Clock.fixed(lateEvening, ZoneOffset.ofHours(3)), SEX_VALUES)
				.birthDate()).isEqualTo(LocalDate.of(2026, 12, 16));
	}

	@Test
	void clockMustBeSupplied() {
		assertThatThrownBy(() -> DemographicsInput.parse(body(null, null, null, null), null, SEX_VALUES))
				.isInstanceOf(NullPointerException.class);
	}

	@Test
	void birthDateBeforeTheStorableDateRangeIsRejected() {
		assertThat(parse(body("1000-01-01", null, null, null))).isNotNull();
		assertRejected(body("0999-12-31", null, null, null), ProfileError.BIRTH_DATE_INVALID, "birthDate");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "1990-4-2", "02.04.1990", "1990-02-30", "2023-02-29", "1990-13-01", "1990-04-02T00:00",
			" 1990-04-02", "19900402" })
	void malformedOrImpossibleBirthDatesAreRejected(String birthDate) {
		assertRejected(body(birthDate, null, null, null), ProfileError.BIRTH_DATE_INVALID, "birthDate");
	}

	@Test
	void leapDayIsAccepted() {
		assertThat(parse(body("2024-02-29", null, null, null)).birthDate()).isEqualTo(LocalDate.of(2024, 2, 29));
	}

	@ParameterizedTest
	@ValueSource(strings = { "female", " FEMALE", "OTHER", "" })
	void sexMustMatchASuppliedValueExactly(String sex) {
		assertRejected(body(null, sex, null, null), ProfileError.VALUE_NOT_ALLOWED, "sex");
	}

	@Test
	void allowedSexValuesMustBeSupplied() {
		assertThatThrownBy(() -> DemographicsInput.parse(body(null, null, null, null), CLOCK, Set.of()))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> DemographicsInput.parse(body(null, null, null, null), CLOCK, null))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void wrongJsonTypesAreRejected() {
		Map<String, Object> dateAsNumber = body(null, null, null, null);
		dateAsNumber.put("birthDate", 19900402);
		assertRejected(dateAsNumber, ProfileError.INVALID_REQUEST, "birthDate");
		Map<String, Object> booleanAsText = body(null, null, null, null);
		booleanAsText.put("pregnant", "true");
		assertRejected(booleanAsText, ProfileError.INVALID_REQUEST, "pregnant");
		Map<String, Object> booleanAsNumber = body(null, null, null, null);
		booleanAsNumber.put("breastfeeding", 1);
		assertRejected(booleanAsNumber, ProfileError.INVALID_REQUEST, "breastfeeding");
	}

	@ParameterizedTest
	@ValueSource(strings = { "birthDate", "sex", "pregnant", "breastfeeding" })
	void everyFieldMustBePresentBecauseTheBodyReplacesTheRecord(String field) {
		Map<String, Object> body = body(null, null, null, null);
		body.remove(field);
		assertRejected(body, ProfileError.INVALID_REQUEST, field);
	}

	@ParameterizedTest
	@ValueSource(strings = { "version", "accountId", "trimester", "tckn" })
	void extraFieldsAreRejected(String field) {
		Map<String, Object> body = body(null, null, null, null);
		body.put(field, null);
		assertRejected(body, ProfileError.INVALID_REQUEST, null);
	}

	@Test
	void missingBodyIsRejected() {
		assertRejected(null, ProfileError.INVALID_REQUEST, null);
	}

	@Test
	void toStringRedactsHealthData() {
		assertThat(parse(body("1990-04-02", "FEMALE", true, null)).toString()).doesNotContain("1990")
				.doesNotContain("FEMALE").doesNotContain("true");
	}

	@ParameterizedTest
	@ValueSource(strings = { "2099-01-01", "1990-02-30" })
	void rejectionsDoNotCarryTheSubmittedValue(String birthDate) {
		assertThatThrownBy(() -> parse(body(birthDate, null, null, null))).satisfies(failure -> {
			assertThat(failure.getCause()).isNull();
			assertThat(failure.toString()).doesNotContain(birthDate.substring(0, 4));
			assertThat(failure.getStackTrace()).isEmpty();
		});
	}

	private static DemographicsInput.Demographics parse(Map<String, Object> body) {
		return DemographicsInput.parse(body, CLOCK, SEX_VALUES);
	}

	private static void assertRejected(Map<String, Object> body, ProfileError error, String field) {
		assertThatThrownBy(() -> parse(body)).isInstanceOfSatisfying(ProfileInputException.class, failure -> {
			assertThat(failure.error).isEqualTo(error);
			assertThat(failure.field).isEqualTo(field);
		});
	}

	private static Map<String, Object> body(String birthDate, String sex, Boolean pregnant, Boolean breastfeeding) {
		Map<String, Object> body = new HashMap<>();
		body.put("birthDate", birthDate);
		body.put("sex", sex);
		body.put("pregnant", pregnant);
		body.put("breastfeeding", breastfeeding);
		return body;
	}
}
