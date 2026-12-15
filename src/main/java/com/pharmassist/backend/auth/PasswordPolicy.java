package com.pharmassist.backend.auth;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * AUTH-04 blocklist: a controlled, bundled list of common and compromised passwords. Plaintext passwords are
 * never sent to an external service. Length is checked by {@link AccountInput}; there are no composition rules.
 */
@Component
class PasswordPolicy {

	static final String BLOCKLIST = "auth/password-blocklist.txt";

	private final Set<String> blocked;

	PasswordPolicy() {
		this(load(BLOCKLIST));
	}

	PasswordPolicy(Set<String> blocked) {
		this.blocked = Set.copyOf(blocked);
	}

	/**
	 * Rejects blocklisted passwords (case-insensitively), a single repeated character and the account's own
	 * email address. Expects NFC-normalized input.
	 */
	boolean isBlocked(String password, String normalizedEmail) {
		String folded = fold(password);
		return blocked.contains(folded) || folded.equals(normalizedEmail)
				|| folded.codePoints().distinct().count() == 1;
	}

	int size() {
		return blocked.size();
	}

	/**
	 * Case folding for comparison only, never for hashing. Turkish dotted and dotless I fold to plain {@code i}
	 * (ROOT lowercasing turns {@code İ} into {@code i} plus U+0307), so {@code ŞİFRE} and {@code şifre} match.
	 */
	static String fold(String password) {
		String lower = Normalizer.normalize(password, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
		return Normalizer.normalize(lower.replace("̇", "").replace('ı', 'i'), Normalizer.Form.NFC);
	}

	private static Set<String> load(String resource) {
		Set<String> entries = new HashSet<>();
		try (BufferedReader reader = new BufferedReader(
				new InputStreamReader(new ClassPathResource(resource).getInputStream(), StandardCharsets.UTF_8))) {
			for (String line; (line = reader.readLine()) != null;) {
				if (!line.isEmpty() && !line.startsWith("#")) {
					entries.add(fold(line));
				}
			}
		}
		catch (IOException missing) {
			throw new UncheckedIOException("Password blocklist " + resource + " cannot be read", missing);
		}
		if (entries.isEmpty()) {
			throw new IllegalStateException("Password blocklist " + resource + " is empty");
		}
		return entries;
	}
}
