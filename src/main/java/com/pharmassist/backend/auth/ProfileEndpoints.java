package com.pharmassist.backend.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.util.matcher.RequestMatcher;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

/**
 * Health profile paths (SCRUM-133). Kept in the auth package with the rest of the security rules, so the
 * dependency runs only from profile to auth; public for the profile module.
 */
public final class ProfileEndpoints {

	public static final String BASE = "/api/v1/profile";
	/** Every profile path, {@link #BASE} included. */
	public static final String ALL = BASE + "/**";
	/** SCRUM-134 rule-based active ingredient allergy assessment; POST only, other methods answer 405. */
	public static final String ACTIVE_ALLERGY_ASSESSMENT = BASE + "/risk-assessment/active-ingredient-allergy";
	private static final RequestMatcher REGISTRATION = pathPattern(AuthEndpoints.TCKN);

	static String[] lists() {
		return new String[] { BASE + "/conditions", BASE + "/medications",
				BASE + "/allergies/active", BASE + "/allergies/excipient" };
	}

	static String[] listPaths(String suffix) {
		return java.util.Arrays.stream(lists()).map(path -> path + suffix).toArray(String[]::new);
	}

	static String[] readPaths() {
		return java.util.stream.Stream.concat(java.util.stream.Stream.of(BASE, BASE + "/demographics",
				BASE + "/catalog/dose-units", BASE + "/catalog/active-ingredients",
				BASE + "/catalog/excipients", BASE + "/catalog/conditions"), java.util.Arrays.stream(lists())).toArray(String[]::new);
	}

	public static boolean isRegistration(HttpServletRequest request) {
		return REGISTRATION.matches(request);
	}

	public static boolean hasVerifiedRegistration(HttpServletRequest request, long owner) {
		return PatientTcknGate.verified(request, owner);
	}

	/** Only the session guard can attest the account for this request. */
	public static boolean hasPatientSession(HttpServletRequest request, long owner) {
		return request.getAttribute(AuthSessionGuard.ACCOUNT_ATTRIBUTE) instanceof AuthSessionRepository.SessionAccount account
				&& account.accountId() == owner && account.active() && "PATIENT".equals(account.role());
	}

	private ProfileEndpoints() {
	}
}
