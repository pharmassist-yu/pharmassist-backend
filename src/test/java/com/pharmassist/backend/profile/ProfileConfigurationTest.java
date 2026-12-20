package com.pharmassist.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** SCRUM-133: the profile clock sits beside the UTC auth clock without taking its by-type injection points. */
class ProfileConfigurationTest {

	private final ApplicationContextRunner context = new ApplicationContextRunner()
			.withBean("authenticationClock", Clock.class, Clock::systemUTC)
			.withUserConfiguration(ProfileConfiguration.class)
			.withBean(ByType.class)
			.withBean(Qualified.class);

	@Test
	void unqualifiedClockInjectionStillGetsTheAuthClock() {
		context.run(started -> {
			assertThat(started).hasNotFailed();
			assertThat(started.getBean(ByType.class).clock.getZone()).isEqualTo(ZoneId.of("Z"));
		});
	}

	@Test
	void qualifiedInjectionGetsTheIstanbulClock() {
		context.run(started -> assertThat(started.getBean(Qualified.class).clock.getZone())
				.isEqualTo(ZoneId.of("Europe/Istanbul")));
	}

	static class ByType {
		final Clock clock;

		ByType(Clock clock) {
			this.clock = clock;
		}
	}

	static class Qualified {
		final Clock clock;

		Qualified(@Qualifier(ProfileConfiguration.CLOCK) Clock clock) {
			this.clock = clock;
		}
	}
}
