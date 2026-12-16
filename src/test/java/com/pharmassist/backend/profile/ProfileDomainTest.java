package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileRecords.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import com.pharmassist.backend.profile.DemographicsInput.Demographics;
import com.pharmassist.backend.profile.ProfileDemographicsService.SexValues;

class ProfileDomainTest {
	private final ProfileRepository repo = mock(ProfileRepository.class);
	private final ProfileListService lists = new ProfileListService(repo);
	private final StaticListableBeanFactory policies = new StaticListableBeanFactory();

	private ProfileDemographicsService at(String instant) {
		return new ProfileDemographicsService(repo, Clock.fixed(Instant.parse(instant), ProfileConfiguration.ZONE),
				policies.getBeanProvider(SexValues.class));
	}

	@ParameterizedTest
	@EnumSource(value = Kind.class, names = {"CONDITION", "ACTIVE", "EXCIPIENT"})
	void listOperationsRetainScopeAndBothVersions(Kind kind) {
		var id = UUID.randomUUID();
		Map<String, Object> body = switch (kind) {
			case CONDITION -> Map.of("conditionId", 42);
			case ACTIVE -> Map.of("type", "ACTIVE", "activeIngredientId", 42);
			case EXCIPIENT -> Map.of("type", "EXCIPIENT", "excipientId", 42);
			default -> throw new AssertionError();
		};
		lists.list(kind);
		lists.add(kind, 4, body);
		lists.update(kind, 5, id, 1, body);
		lists.delete(kind, 6, id, 2);
		lists.declare(kind, 7, Status.NONE_REPORTED);
		verify(repo).list(kind);
		verify(repo).add(eq(4L), argThat(i -> i.kind() == kind && i.catalogId() == 42));
		verify(repo).replace(eq(5L), eq(id), eq(1L), argThat(i -> i.kind() == kind && i.catalogId() == 42));
		verify(repo).remove(kind, 6, id, 2);
		verify(repo).declare(kind, 7, Status.NONE_REPORTED);
	}

	@Test
	void rejectsSpoofedFieldsAndMixedAllergies() {
		assertThatThrownBy(() -> lists.add(Kind.CONDITION, 0, Map.of("conditionId", 7, "release", "2026-01")))
				.isInstanceOf(ProfileInputException.class);
		assertThatThrownBy(() -> lists.add(Kind.ACTIVE, 0, Map.of("type", "EXCIPIENT", "activeIngredientId", 2)))
				.isInstanceOf(ProfileInputException.class);
		assertThatThrownBy(() -> lists.add(Kind.EXCIPIENT, 0, Map.of("ingredientId", 9)))
				.isInstanceOf(ProfileInputException.class);
		assertThatThrownBy(() -> lists.add(Kind.EXCIPIENT, 0,
				Map.of("type", "EXCIPIENT", "activeIngredientId", 2, "excipientId", 2)))
				.isInstanceOf(ProfileInputException.class);
		verifyNoInteractions(repo);
	}

	@Test
	void derivesCompletedYearsAtIstanbulMidnightFromTheSameRecord() {
		when(repo.demographics()).thenReturn(new ProfileRepository.Personal(9,
				new Demographics(LocalDate.of(2000, 7, 1), null, null, false)));
		assertThat(at("2026-06-30T20:59:59Z").read().age()).isEqualTo(25);
		assertThat(at("2026-06-30T21:00:00Z").read().age()).isEqualTo(26);
		verify(repo, never()).saveDemographics(anyLong(), any());
	}

	@Test
	void leapDayUsesCompletedCalendarYears() {
		when(repo.demographics()).thenReturn(new ProfileRepository.Personal(1,
				new Demographics(LocalDate.of(2000, 2, 29), null, false, null)));
		assertThat(at("2025-02-28T10:00:00Z").read().age()).isEqualTo(24);
		assertThat(at("2025-03-01T10:00:00Z").read().age()).isEqualTo(25);
	}

	@Test
	void missingAgeAndUnknownBooleanRemainDistinctFromFalseWithoutSexPolicy() {
		var input = body();
		var data = new Demographics(null, null, false, null);
		when(repo.saveDemographics(2, data)).thenReturn(new ProfileRepository.Personal(3, data));
		var result = at("2026-01-01T00:00:00Z").update(2, input);
		assertThat(result.age()).isNull();
		assertThat(result.demographics().pregnant()).isFalse();
		assertThat(result.demographics().breastfeeding()).isNull();
		assertThat(result.version()).isEqualTo(3);
	}

	@Test
	void nonNullSexRequiresAnApprovedPolicyAndExactMatch() {
		var input = body();
		input.put("sex", "SYNTHETIC");
		assertThatThrownBy(() -> at("2026-01-01T00:00:00Z").update(0, input)).hasMessage("POLICY_UNAVAILABLE");
		policies.addBean("policy", new SexValues(Set.of("SYNTHETIC")));
		input.put("sex", "synthetic");
		assertThatThrownBy(() -> at("2026-01-01T00:00:00Z").update(0, input)).isInstanceOf(ProfileInputException.class);
		verifyNoInteractions(repo);
		input.put("sex", "SYNTHETIC");
		var data = new Demographics(null, "SYNTHETIC", false, null);
		when(repo.saveDemographics(0, data)).thenReturn(new ProfileRepository.Personal(1, data));
		assertThat(at("2026-01-01T00:00:00Z").update(0, input).demographics()).isEqualTo(data);
	}

	private Map<String, Object> body() {
		var body = new HashMap<String, Object>();
		body.put("birthDate", null);
		body.put("sex", null);
		body.put("pregnant", false);
		body.put("breastfeeding", null);
		return body;
	}
}
