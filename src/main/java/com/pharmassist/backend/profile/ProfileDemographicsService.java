package com.pharmassist.backend.profile;

import java.time.Clock;
import java.time.LocalDate;
import java.time.Period;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import com.pharmassist.backend.profile.DemographicsInput.Demographics;

@Service
class ProfileDemographicsService {
	/** Only an approved K11 policy can supply non-null sex codes. No inferred clinical rules. */
	record SexValues(Set<String> allowed) {
		SexValues {
			allowed = Set.copyOf(allowed);
			if (allowed.isEmpty() || allowed.stream().anyMatch(String::isBlank)) {
				throw new IllegalArgumentException("Invalid sex policy");
			}
		}
	}

	record View(long version, Demographics demographics, Integer age) {
		@Override public String toString() { return "View[redacted]"; }
	}

	private final ProfileRepository profiles;
	private final Clock clock;
	private final ObjectProvider<SexValues> values;

	ProfileDemographicsService(ProfileRepository profiles, @Qualifier(ProfileConfiguration.CLOCK) Clock clock,
			ObjectProvider<SexValues> values) {
		this.profiles = profiles;
		this.clock = clock;
		this.values = values;
	}

	View read() {
		return view(profiles.demographics());
	}

	View view(ProfileRepository.Personal personal) {
		return view(personal, LocalDate.now(clock));
	}

	View update(long expectedVersion, Map<String, Object> body) {
		Clock requestClock = Clock.fixed(clock.instant(), clock.getZone());
		Demographics data = DemographicsInput.parseWithPolicy(body, requestClock, sex -> {
			SexValues policy = ProfileConfiguration.soleProvider(values);
			if (policy == null) throw new ProfileStorageException(ProfileStorageException.Reason.POLICY_UNAVAILABLE);
			return policy.allowed().contains(sex);
		});
		return view(profiles.saveDemographics(expectedVersion, data), LocalDate.now(requestClock));
	}

	private static View view(ProfileRepository.Personal personal, LocalDate today) {
		LocalDate birth = personal.data().birthDate();
		if (birth != null && birth.isAfter(today)) throw new ProfileStorageException(ProfileStorageException.Reason.CORRUPT);
		Integer age = birth == null ? null : Period.between(birth, today).getYears();
		return new View(personal.version(), personal.data(), age);
	}
}
