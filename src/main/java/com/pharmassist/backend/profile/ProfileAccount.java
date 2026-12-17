package com.pharmassist.backend.profile;

import java.util.OptionalLong;
import java.util.regex.Pattern;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;

/**
 * The only source of the account id for profile code: {@link Authentication#getName()}, which the auth session
 * guard has already matched to the stored session. Never taken from a path, query or body.
 */
final class ProfileAccount {

	/** A positive decimal {@code long} without sign, leading zeros or whitespace, as the login stores it. */
	private static final Pattern CANONICAL_ID = Pattern.compile("[1-9][0-9]{0,18}");

	private ProfileAccount() {
	}

	/** Empty when there is no authenticated user or the name is not a canonical positive id. */
	static OptionalLong id(Authentication authentication) {
		if (authentication == null || !authentication.isAuthenticated()
				|| authentication instanceof AnonymousAuthenticationToken) {
			return OptionalLong.empty();
		}
		String name = authentication.getName();
		if (name == null || !CANONICAL_ID.matcher(name).matches()) {
			return OptionalLong.empty();
		}
		try {
			return OptionalLong.of(Long.parseLong(name));
		}
		catch (NumberFormatException beyondLong) {
			return OptionalLong.empty();
		}
	}
}
