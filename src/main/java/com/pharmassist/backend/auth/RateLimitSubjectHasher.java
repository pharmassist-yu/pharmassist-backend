package com.pharmassist.backend.auth;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.util.Arrays;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * HMAC-SHA256 of rate-limit subjects (normalized email or client IP), so {@code auth_rate_limit} never stores
 * a raw or brute-forceable value. The key comes only from {@code PHARMASSIST_RATE_LIMIT_HMAC_KEY}; there is no
 * default. The key is validated by {@link RateLimitKeyPolicy} in every profile, local and default included;
 * staging applies the same policy again before startup.
 */
@Component
class RateLimitSubjectHasher {

	static final String KEY_VARIABLE = RateLimitKeyPolicy.VARIABLE;
	private static final String ALGORITHM = "HmacSHA256";

	private final SecretKeySpec key;

	RateLimitSubjectHasher(@Value("${" + KEY_VARIABLE + ":}") String encodedKey) {
		byte[] decoded = RateLimitKeyPolicy.decode(encodedKey);
		try {
			this.key = new SecretKeySpec(decoded, ALGORITHM);
		}
		finally {
			Arrays.fill(decoded, (byte) 0);
		}
	}

	/** Domain-separated by scope, so one subject hashes differently for login and registration limits. */
	byte[] hash(RateLimitScope scope, String subject) {
		try {
			Mac mac = Mac.getInstance(ALGORITHM);
			mac.init(key);
			mac.update(scope.name().getBytes(StandardCharsets.UTF_8));
			mac.update((byte) 0);
			return mac.doFinal(subject.getBytes(StandardCharsets.UTF_8));
		}
		catch (InvalidKeyException invalid) {
			throw new IllegalStateException(KEY_VARIABLE + " cannot be used as an HMAC-SHA256 key");
		}
		catch (GeneralSecurityException unavailable) {
			throw new IllegalStateException("HMAC-SHA256 is not available", unavailable);
		}
	}

	@Override
	public String toString() {
		return "RateLimitSubjectHasher[key redacted]";
	}
}
