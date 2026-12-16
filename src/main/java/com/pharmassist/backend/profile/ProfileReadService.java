package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileResponse.*;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** All sections of the combined GET must come from one consistent read. */
@Service
class ProfileReadService {
	private final ProfileDemographicsService demographics;
	private final ProfileRepository profiles;

	ProfileReadService(ProfileDemographicsService demographics, ProfileRepository profiles) {
		this.demographics = demographics;
		this.profiles = profiles;
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ProfileResponse read() {
		var profile = profiles.healthProfile();
		return new ProfileResponse(Personal.from(demographics.view(profile.personal())), Items.from(profile.conditions()),
				new Allergies(Items.from(profile.active()), Items.from(profile.excipient())),
				Items.from(profile.medications()));
	}
}
