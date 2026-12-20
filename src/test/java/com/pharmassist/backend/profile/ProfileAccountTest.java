package com.pharmassist.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/** SCRUM-133: the account id is read only from {@code Authentication.getName()}, and only in canonical form. */
class ProfileAccountTest {

	@ParameterizedTest
	@ValueSource(longs = { 1, 7, 42, Long.MAX_VALUE })
	void canonicalIdsAreRead(long id) {
		assertThat(ProfileAccount.id(patient(Long.toString(id)))).hasValue(id);
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "0", "007", "-7", "+7", " 7", "7 ", "7.0", "1e3", "patient@example.com",
			"9223372036854775808", "99999999999999999999", "٧" })
	void anythingElseIsRejected(String name) {
		assertThat(ProfileAccount.id(patient(name))).isEmpty();
	}

	@Test
	void missingUnauthenticatedOrAnonymousAuthenticationIsRejected() {
		assertThat(ProfileAccount.id(null)).isEmpty();
		assertThat(ProfileAccount.id(UsernamePasswordAuthenticationToken.unauthenticated("7", null))).isEmpty();
		assertThat(ProfileAccount.id(new AnonymousAuthenticationToken("key", "7",
				List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))))).isEmpty();
	}

	private static UsernamePasswordAuthenticationToken patient(String name) {
		return UsernamePasswordAuthenticationToken.authenticated(name, null,
				List.of(new SimpleGrantedAuthority("ROLE_PATIENT")));
	}
}
