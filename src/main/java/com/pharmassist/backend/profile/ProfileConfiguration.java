package com.pharmassist.backend.profile;

import java.time.Clock;
import java.time.ZoneId;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;

import com.pharmassist.backend.auth.RateLimitKeyPolicy;
import com.pharmassist.backend.auth.TcknKeyPolicy;

/** SCRUM-133 health profile beans. */
@Configuration(proxyBeanMethods = false)
class ProfileConfiguration {
	// A primary bean must not hide a second provider during an integration rollout.
	static <T> T soleProvider(ObjectProvider<T> candidates) {
		var matches = candidates.stream().limit(2).toList();
		return matches.size() == 1 ? matches.getFirst() : null;
	}

	/** Qualifier of {@link #profileClock()}. */
	static final String CLOCK = "profileClock";
	/** The zone that decides "today" for birth date validation (SCRUM-133 decision). */
	static final ZoneId ZONE = ZoneId.of("Europe/Istanbul");

	/**
	 * Not a default candidate: the auth services inject {@link Clock} by type and keep the UTC
	 * {@code authenticationClock}; profile code asks for this one with {@code @Qualifier(ProfileConfiguration.CLOCK)}.
	 */
	@Bean(name = CLOCK, defaultCandidate = false)
	Clock profileClock() {
		return Clock.system(ZONE);
	}

	/** FR-1.9 codes (K11 decision, 2026-12-16). null keeps "not stated"; labels are a client concern. */
	static final Set<String> SEX_CODES = Set.of("FEMALE", "MALE");

	@Bean
	ProfileDemographicsService.SexValues profileSexValues() {
		return new ProfileDemographicsService.SexValues(SEX_CODES);
	}

	/**
	 * Present only when the variable is set. Unset keeps the fail-closed 503 for every profile
	 * read and write; a set but invalid or reused key stops startup instead.
	 */
	@Bean
	@Lazy(false)
	@ConditionalOnProperty(EnvironmentProfileKeyProvider.VARIABLE)
	ProfileKeyProvider environmentProfileKeyProvider(Environment environment) {
		return EnvironmentProfileKeyProvider.fromEnvironment(
				environment.getProperty(EnvironmentProfileKeyProvider.VARIABLE),
				environment.getProperty(TcknKeyPolicy.ENCRYPTION_VARIABLE),
				environment.getProperty(TcknKeyPolicy.LOOKUP_VARIABLE),
				environment.getProperty(RateLimitKeyPolicy.VARIABLE));
	}
}
