package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.pharmassist.backend.medication.ConditionCatalog;
import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;

/**
 * SCRUM-150: server-side acceptance of the TCKN gate through the real HTTP filter chain and a disposable MySQL.
 *
 * Case IDs match docs/testing/tckn-validation-access-test-report.md (A = access, U = uniqueness, K = concurrency,
 * S = storage, L = logs, V/X/C/R = validation). Every identifier is generated here from an artificial 9-digit prefix,
 * so the checksum-valid values are synthetic and no 11-digit value is committed. Assertion messages use
 * {@link #mask(String)}. Not transactional: rows are removed after each test.
 */
@IsolatedDatabaseTest
@AutoConfigureMockMvc
@org.springframework.context.annotation.Import(com.pharmassist.backend.profile.ProfileEncryptionServiceTest.TestKeys.class)
@ExtendWith(OutputCaptureExtension.class)
class TcknAcceptanceHttpTest {

	private static final String PASSWORD = "mavi bisiklet ve kırmızı kapı";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@MockitoBean
	ConditionCatalog conditions;

	private final List<String> emails = new ArrayList<>();

	@BeforeEach
	void cleanRateLimits() {
		jdbc.update("DELETE FROM auth_rate_limit");
	}

	@AfterEach
	void removeSyntheticRows() {
		for (String email : emails) {
			for (String table : List.of("patient_profile_entry", "patient_profile_list_state", "patient_health_profile")) {
				jdbc.update("DELETE p FROM " + table + " p JOIN user_account u ON u.account_id=p.account_id WHERE u.email=?",
						email);
			}
			jdbc.update("""
					DELETE s FROM spring_session s
					JOIN auth_session_activity a ON a.session_primary_id = s.primary_id
					JOIN user_account u ON u.account_id = a.account_id
					WHERE u.email = ?
					""", email);
			jdbc.update("DELETE t FROM patient_tckn t JOIN user_account u ON u.account_id=t.account_id WHERE u.email=?",
					email);
			jdbc.update("DELETE r FROM tckn_rate_limit r JOIN user_account u ON u.account_id=r.account_id WHERE u.email=?",
					email);
			jdbc.update("DELETE FROM user_account WHERE email = ?", email);
		}
		jdbc.update("DELETE FROM spring_session WHERE principal_name IS NULL");
		jdbc.update("DELETE FROM auth_rate_limit");
	}

	// ---- Synthetic identifiers (not government identities) ----

	/** Builds a checksum-valid identifier from a 9-digit prefix whose first digit is 1-9. */
	static String valid(String prefix9) {
		int[] d = new int[11];
		for (int i = 0; i < 9; i++) {
			d[i] = prefix9.charAt(i) - '0';
		}
		int odd = d[0] + d[2] + d[4] + d[6] + d[8];
		int even = d[1] + d[3] + d[5] + d[7];
		d[9] = Math.floorMod(odd * 7 - even, 10);
		int sum = 0;
		for (int i = 0; i < 10; i++) {
			sum += d[i];
		}
		d[10] = sum % 10;
		StringBuilder out = new StringBuilder();
		for (int digit : d) {
			out.append(digit);
		}
		return out.toString();
	}

	/** A fresh valid identifier no other test run has used. */
	static String freshValid() {
		Random random = ThreadLocalRandom.current();
		StringBuilder prefix = new StringBuilder().append(1 + random.nextInt(9));
		for (int i = 1; i < 9; i++) {
			prefix.append(random.nextInt(10));
		}
		return valid(prefix.toString());
	}

	/** Evidence format: first 3 and last 2 digits only. */
	static String mask(String value) {
		return value.length() == 11 ? value.substring(0, 3) + "******" + value.substring(9) : "<" + value.length() + " chars>";
	}

	/** Same value with the 11th digit changed. */
	static String badEleventh(String valid) {
		char last = valid.charAt(10);
		return valid.substring(0, 10) + (char) ('0' + (last - '0' + 1) % 10);
	}

	/** Same value with the 10th digit changed and the 11th recomputed so only the 10th check fails. */
	static String badTenthConsistentEleventh(String valid) {
		int tenth = (valid.charAt(9) - '0' + 1) % 10;
		int sum = 0;
		for (int i = 0; i < 9; i++) {
			sum += valid.charAt(i) - '0';
		}
		return valid.substring(0, 9) + tenth + (sum + tenth) % 10;
	}

	// ---- V / C: validation through HTTP ----

	@Test
	void validIdentifiersAreAcceptedAndRepeatingTheSameOneIsIdempotent() throws Exception {
		Patient patient = patient();
		for (int i = 0; i < 3; i++) {
			String tckn = freshValid();
			Patient fresh = i == 0 ? patient : patient();
			submit(fresh, tckn).andExpect(status().isOk()).andExpect(jsonPath("$.tcknRegistered").value(true));
			String registeredAt = jdbc.queryForObject("SELECT CAST(registered_at AS CHAR) FROM patient_tckn WHERE account_id=?",
					String.class, fresh.accountId());
			submit(fresh, tckn).andExpect(status().isOk());
			assertThat(jdbc.queryForObject("SELECT CAST(registered_at AS CHAR) FROM patient_tckn WHERE account_id=?",
					String.class, fresh.accountId())).as("V01-V03 registered_at unchanged").isEqualTo(registeredAt);
			assertThat(records(fresh)).isEqualTo(1);
		}
	}

	@Test
	void malformedBodiesAreRejectedWithoutServerErrorsOrStoredRows(CapturedOutput output) throws Exception {
		String valid = freshValid();
		// Each entry: raw JSON body. Rejected before the rate limiter, so one account is enough.
		List<String> bodies = List.of("{\"tckn\":\"\"}", // X01 empty is counted by the service, handled below
				"{\"tckn\":12345678901}", // X09 number
				"{\"tckn\":null}", // X10
				"{\"tckn\":\"" + valid + "\",\"extra\":1}", // X11
				"{\"tckn\":\"" + valid + "\",\"tckn\":\"" + valid + "\"}", // X12 duplicate key
				"{\"tckn\":\"" + valid, // X13 truncated
				"[]", "\"" + valid + "\"", "{}");
		Patient patient = patient();
		for (String body : bodies) {
			MockHttpServletResponse response = putRaw(patient, body).andReturn().getResponse();
			assertThat(response.getStatus()).as("malformed body must be 400").isEqualTo(400);
			String text = response.getContentAsString(StandardCharsets.UTF_8);
			assertThat(text).doesNotContain(valid).contains("\"code\":\"INVALID_");
		}
		assertThat(records(patient)).isZero();
		assertThat(output.getAll()).doesNotContain(valid);
	}

	@Test
	void invalidValuesAreRejectedWithInvalidTcknAndCountTowardsTheLimit(CapturedOutput output) throws Exception {
		String valid = freshValid();
		List<String> invalid = new ArrayList<>(List.of("", // X01
				valid.substring(0, 10), // X02
				valid + "1", // X03
				"0" + valid.substring(1), // X04 leading zero
				"abcdefghijk", // X05
				" " + valid.substring(0, 10), // X06
				valid.substring(0, 5) + "-" + valid.substring(5, 10), // X07
				"١٢٣٤٥٦٧٨٩٠١", // X08 Arabic-Indic digits
				badEleventh(valid), // C02
				badTenthConsistentEleventh(valid))); // C03
		Patient patient = null;
		int onPatient = 0;
		for (String value : invalid) {
			if (patient == null || onPatient == 4) {
				patient = patient();
				onPatient = 0;
			}
			onPatient++;
			submit(patient, value).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TCKN"))
					.andExpect(jsonPath("$.field").value("tckn"));
			assertThat(records(patient)).as("no row for " + mask(value)).isZero();
		}
		assertThat(output.getAll()).doesNotContain(valid).doesNotContain(badEleventh(valid));
	}

	@Test
	void sixthAttemptInTheWindowIsRateLimitedEvenWithAValidValue() throws Exception {
		Patient patient = patient();
		String valid = freshValid();
		for (int i = 0; i < 5; i++) {
			submit(patient, badEleventh(valid)).andExpect(status().isBadRequest());
		}
		MockHttpServletResponse limited = submit(patient, valid).andExpect(status().isTooManyRequests()).andReturn()
				.getResponse(); // R01
		assertThat(limited.getHeader("Retry-After")).isNotBlank();
		assertThat(records(patient)).isZero();
	}

	// ---- A: access before registration ----

	@Test
	void anonymousRequestsAreUnauthorized() throws Exception {
		mvc.perform(get("/api/v1/profile").with(remote(ip()))).andExpect(status().isUnauthorized());
		mvc.perform(nativeJson(put(AuthEndpoints.TCKN), "{\"tckn\":\"" + freshValid() + "\"}", ip()))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void everyProfilePathAndMethodIsBlockedUntilRegistration() throws Exception {
		Patient patient = patient();
		List<String> paths = new ArrayList<>(List.of(ProfileEndpoints.readPaths()));
		paths.addAll(List.of(ProfileEndpoints.listPaths("/anything")));
		paths.add(ProfileEndpoints.ACTIVE_ALLERGY_ASSESSMENT);
		paths.add(ProfileEndpoints.BASE + "/does-not-exist");
		for (String path : paths) {
			for (MockHttpServletRequestBuilder builder : List.of(get(path), put(path), post(path), delete(path))) {
				MockHttpServletResponse response = mvc
						.perform(builder.header(AuthTransport.TOKEN_HEADER, patient.token())
								.header(AuthTransport.TRANSPORT_HEADER, AuthTransport.NATIVE_TRANSPORT)
								.contentType(MediaType.APPLICATION_JSON).content("{}").with(remote(patient.ip())))
						.andReturn().getResponse();
				String body = response.getContentAsString(StandardCharsets.UTF_8);
				assertThat(response.getStatus()).as("A02 " + path + " " + body)
						.isEqualTo(403);
				assertThat(body).contains("\"code\":\"TCKN_REQUIRED\"");
			}
		}
	}

	@Test
	void registrationOpensTheGateButNotEveryEndpoint() throws Exception {
		Patient patient = patient();
		mvc.perform(get("/api/v1/profile/catalog/dose-units").header(AuthTransport.TOKEN_HEADER, patient.token())
				.with(remote(patient.ip()))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("TCKN_REQUIRED"));
		submit(patient, freshValid()).andExpect(status().isOk());
		mvc.perform(get("/api/v1/profile/catalog/dose-units").header(AuthTransport.TOKEN_HEADER, patient.token())
				.with(remote(patient.ip()))).andExpect(status().isOk());
		// A03: unlisted paths stay denied by default after registration.
		mvc.perform(get("/api/v1/profile/unmapped").header(AuthTransport.TOKEN_HEADER, patient.token())
				.with(remote(patient.ip()))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
	}

	@Test
	void nonPatientRolesAreForbiddenBeforeTheGate() throws Exception {
		Patient patient = patient("HEALTHCARE_PERSONNEL");
		submit(patient, freshValid()).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
		mvc.perform(get("/api/v1/profile").header(AuthTransport.TOKEN_HEADER, patient.token()).with(remote(patient.ip())))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
		assertThat(records(patient)).isZero();
	}

	@Test
	void webWriteWithoutCsrfIsRejectedAndNeverStores() throws Exception {
		Patient patient = patient();
		String tckn = freshValid();
		// Cookie transport: no CSRF token header on the write.
		String cookie = webCookie(patient.email());
		mvc.perform(put(AuthEndpoints.TCKN).cookie(new jakarta.servlet.http.Cookie(AuthTransport.SESSION_COOKIE, cookie))
				.contentType(MediaType.APPLICATION_JSON).content("{\"tckn\":\"" + tckn + "\"}").with(remote(ip())))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID")); // A07
		assertThat(records(patient)).isZero();
	}

	// ---- U: uniqueness ----

	@Test
	void anotherActiveAccountCannotTakeARegisteredIdentifier() throws Exception {
		String tckn = freshValid();
		Patient owner = patient();
		Patient other = patient();
		submit(owner, tckn).andExpect(status().isOk());
		String body = submit(other, tckn).andExpect(status().isConflict()).andExpect(jsonPath("$.code")
				.value("TCKN_REGISTRATION_CONFLICT")).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(body).doesNotContain(tckn).doesNotContain(owner.email()).doesNotContain(String.valueOf(owner.accountId()));
		assertThat(records(other)).isZero(); // U01
		mvc.perform(get("/api/v1/profile").header(AuthTransport.TOKEN_HEADER, other.token()).with(remote(other.ip())))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("TCKN_REQUIRED"));
	}

	@Test
	void aDeactivatedAccountKeepsOwnershipOfItsIdentifier() throws Exception {
		String tckn = freshValid();
		Patient owner = patient();
		Patient other = patient();
		submit(owner, tckn).andExpect(status().isOk());
		jdbc.update("UPDATE user_account SET account_status='INACTIVE', deactivated_at=UTC_TIMESTAMP(6) WHERE account_id=?",
				owner.accountId());
		submit(other, tckn).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TCKN_REGISTRATION_CONFLICT")); // U02
		assertThat(records(other)).isZero();
		assertThat(records(owner)).isEqualTo(1);
		// U03: the inactive holder can no longer use its session.
		submit(owner, tckn).andExpect(status().isUnauthorized());
	}

	@Test
	void aRegisteredAccountCannotReplaceItsIdentifier() throws Exception {
		Patient patient = patient();
		String first = freshValid();
		submit(patient, first).andExpect(status().isOk());
		submit(patient, freshValid()).andExpect(status().isConflict()); // U04
		submit(patient, first).andExpect(status().isOk());
		assertThat(records(patient)).isEqualTo(1);
	}

	// ---- K: concurrency over HTTP ----

	@Test
	void tenAccountsRacingForOneIdentifierProduceExactlyOneWinner() throws Exception {
		String tckn = freshValid();
		List<Patient> patients = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			patients.add(patient());
		}
		List<Integer> statuses = race(patients.stream().map(p -> (Callable<Integer>) () -> putStatus(p, tckn)).toList());
		assertThat(statuses.stream().filter(s -> s == 200).count()).as("K01 winners").isEqualTo(1);
		assertThat(statuses.stream().filter(s -> s == 409).count()).as("K01 conflicts").isEqualTo(9);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM patient_tckn WHERE account_id IN (" + ids(patients) + ")",
				Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("""
				SELECT COUNT(DISTINCT tckn_lookup_hash) FROM patient_tckn WHERE account_id IN (%s)
				""".formatted(ids(patients)), Integer.class)).isEqualTo(1);
	}

	@Test
	void oneAccountSubmittingTheSameIdentifierInParallelStaysIdempotent() throws Exception {
		Patient patient = patient();
		String tckn = freshValid();
		List<Integer> statuses = race(java.util.stream.IntStream.range(0, 4)
				.mapToObj(i -> (Callable<Integer>) () -> putStatus(patient, tckn)).toList());
		assertThat(statuses).as("K02").containsOnly(200);
		assertThat(records(patient)).isEqualTo(1);
	}

	@Test
	void oneAccountSubmittingDifferentIdentifiersInParallelKeepsOneOfThem() throws Exception {
		Patient patient = patient();
		List<String> values = List.of(freshValid(), freshValid(), freshValid());
		List<Integer> statuses = race(values.stream().map(v -> (Callable<Integer>) () -> putStatus(patient, v)).toList());
		assertThat(statuses.stream().filter(s -> s == 200).count()).as("K03").isEqualTo(1);
		assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(2);
		assertThat(records(patient)).isEqualTo(1);
	}

	// ---- S: storage ----

	@Test
	void storedRecordsHoldNoPlaintextAndEachAccountGetsDifferentCiphertext() throws Exception {
		Patient a = patient();
		Patient b = patient();
		String tckn = freshValid();
		String other = freshValid();
		submit(a, tckn).andExpect(status().isOk());
		submit(b, other).andExpect(status().isOk());
		var row = jdbc.queryForMap("""
				SELECT OCTET_LENGTH(tckn_encrypted) c, OCTET_LENGTH(encryption_nonce) n, OCTET_LENGTH(tckn_lookup_hash) h,
				       key_version v, HEX(tckn_encrypted) ch, HEX(tckn_lookup_hash) hh, HEX(encryption_nonce) nh
				FROM patient_tckn WHERE account_id=?""", a.accountId());
		assertThat(((Number) row.get("c")).intValue()).as("S01 ciphertext").isEqualTo(27);
		assertThat(((Number) row.get("n")).intValue()).isEqualTo(12);
		assertThat(((Number) row.get("h")).intValue()).isEqualTo(32);
		assertThat(((Number) row.get("v")).intValue()).isGreaterThan(0);
		String asciiHex = HexFormat.of().withUpperCase().formatHex(tckn.getBytes(StandardCharsets.US_ASCII));
		for (String column : List.of("ch", "hh", "nh")) {
			assertThat((String) row.get(column)).as("S01 " + column).doesNotContain(asciiHex);
		}
		// S02: the value appears in no column of either TCKN table, and not in the rate-limit table.
		for (String table : List.of("patient_tckn", "tckn_rate_limit")) {
			var rows = jdbc.queryForList("SELECT * FROM " + table + " WHERE account_id IN (?, ?)", a.accountId(), b.accountId());
			for (var r : rows) {
				for (Object cell : r.values()) {
					String text = cell instanceof byte[] bytes ? new String(bytes, StandardCharsets.ISO_8859_1)
							: String.valueOf(cell);
					assertThat(text).as("S02 " + table).doesNotContain(tckn).doesNotContain(other);
				}
			}
		}
		// S03: same value for a different account never reuses a ciphertext (the second account is rejected, so compare
		// two different accounts with different values and check nonces differ).
		assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT encryption_nonce) FROM patient_tckn WHERE account_id IN (?, ?)",
				Integer.class, a.accountId(), b.accountId())).isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT tckn_encrypted) FROM patient_tckn WHERE account_id IN (?, ?)",
				Integer.class, a.accountId(), b.accountId())).isEqualTo(2);
	}

	@Test
	void noApiResponseAfterRegistrationContainsTheIdentifierOrAHash() throws Exception {
		Patient patient = patient();
		String tckn = freshValid();
		submit(patient, tckn).andExpect(status().isOk());
		String hash = HexFormat.of().formatHex(jdbc.queryForObject(
				"SELECT tckn_lookup_hash FROM patient_tckn WHERE account_id=?", byte[].class, patient.accountId()));
		List<String> bodies = new ArrayList<>();
		bodies.add(mvc.perform(get(AuthEndpoints.ME).header(AuthTransport.TOKEN_HEADER, patient.token())
				.with(remote(patient.ip()))).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
		bodies.add(mvc.perform(nativeJson(post(AuthEndpoints.LOGIN),
				"{\"email\":\"%s\",\"password\":\"%s\"}".formatted(patient.email(), PASSWORD), ip())).andReturn().getResponse()
				.getContentAsString(StandardCharsets.UTF_8));
		bodies.add(mvc.perform(get("/api/v1/profile").header(AuthTransport.TOKEN_HEADER, patient.token())
				.with(remote(patient.ip()))).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
		bodies.add(submit(patient, tckn).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
		bodies.add(submit(patient, badEleventh(tckn)).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
		for (String body : bodies) {
			assertThat(body).as("D03").doesNotContain(tckn).doesNotContain(hash);
		}
	}

	// ---- L: logs ----

	@Test
	void logsNeverContainIdentifiersOrHashesOnAnyOutcome(CapturedOutput output) throws Exception {
		String tckn = freshValid();
		String wrong = badEleventh(tckn);
		Patient owner = patient();
		Patient other = patient();
		Patient limited = patient();
		submit(owner, tckn).andExpect(status().isOk()); // success
		submit(owner, tckn).andExpect(status().isOk()); // idempotent
		submit(owner, freshValid()).andExpect(status().isConflict()); // replace
		submit(other, tckn).andExpect(status().isConflict()); // cross account
		submit(other, wrong).andExpect(status().isBadRequest()); // invalid
		putRaw(other, "{\"tckn\":\"" + tckn).andExpect(status().isBadRequest()); // malformed
		putRaw(other, "{\"tckn\":\"" + "9".repeat(5000) + "\"}"); // oversized
		for (int i = 0; i < 6; i++) {
			submit(limited, wrong); // reaches 429
		}
		String hash = HexFormat.of().formatHex(jdbc.queryForObject(
				"SELECT tckn_lookup_hash FROM patient_tckn WHERE account_id=?", byte[].class, owner.accountId()));
		String log = output.getAll();
		assertThat(log).as("L01 identifier").doesNotContain(tckn);
		assertThat(log).as("L01 invalid identifier").doesNotContain(wrong);
		assertThat(log).as("L01 lookup hash").doesNotContain(hash);
		assertThat(log).as("L01 password").doesNotContain(PASSWORD);
		assertThat(log).as("L01 SQL").doesNotContainIgnoringCase("insert into patient_tckn");
	}

	// ---- Helpers ----

	private record Patient(long accountId, String email, String token, String ip) {
	}

	private Patient patient() throws Exception {
		return patient("PATIENT");
	}

	private Patient patient(String role) throws Exception {
		String email = "tckn150-" + UUID.randomUUID() + "@example.com";
		emails.add(email);
		String registerIp = ip();
		mvc.perform(nativeJson(post(AuthEndpoints.REGISTER),
				"{\"fullName\":\"Synthetic Patient\",\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD),
				registerIp)).andExpect(status().isCreated());
		jdbc.update("UPDATE user_account SET role=? WHERE email=?", role, email);
		String loginIp = ip();
		String token = mvc.perform(nativeJson(post(AuthEndpoints.LOGIN),
				"{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD), loginIp)).andExpect(status().isOk())
				.andReturn().getResponse().getHeader(AuthTransport.TOKEN_HEADER);
		long id = jdbc.queryForObject("SELECT account_id FROM user_account WHERE email=?", Long.class, email);
		return new Patient(id, email, token, loginIp);
	}

	private String webCookie(String email) throws Exception {
		MockHttpServletResponse csrf = mvc.perform(get(AuthEndpoints.CSRF).with(remote(ip()))).andReturn().getResponse();
		String anonymous = csrf.getHeader("Set-Cookie");
		String anonymousValue = anonymous.substring(anonymous.indexOf('=') + 1, anonymous.indexOf(';'));
		String body = csrf.getContentAsString(StandardCharsets.UTF_8);
		String header = com.jayway.jsonpath.JsonPath.read(body, "$.headerName");
		String token = com.jayway.jsonpath.JsonPath.read(body, "$.token");
		String setCookie = mvc.perform(post(AuthEndpoints.LOGIN)
				.cookie(new jakarta.servlet.http.Cookie(AuthTransport.SESSION_COOKIE, anonymousValue)).header(header, token)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD)).with(remote(ip())))
				.andExpect(status().isOk()).andReturn().getResponse().getHeader("Set-Cookie");
		return setCookie.substring(setCookie.indexOf('=') + 1, setCookie.indexOf(';'));
	}

	private org.springframework.test.web.servlet.ResultActions submit(Patient patient, String tckn) throws Exception {
		return putRaw(patient, "{\"tckn\":\"" + tckn + "\"}");
	}

	private org.springframework.test.web.servlet.ResultActions putRaw(Patient patient, String body) throws Exception {
		return mvc.perform(nativeJson(put(AuthEndpoints.TCKN), body, patient.ip()).header(AuthTransport.TOKEN_HEADER,
				patient.token()));
	}

	private int putStatus(Patient patient, String tckn) throws Exception {
		return submit(patient, tckn).andReturn().getResponse().getStatus();
	}

	private int records(Patient patient) {
		return jdbc.queryForObject("SELECT COUNT(*) FROM patient_tckn WHERE account_id=?", Integer.class, patient.accountId());
	}

	private static String ids(List<Patient> patients) {
		return String.join(",", patients.stream().map(p -> String.valueOf(p.accountId())).toList());
	}

	/** Starts all tasks together and returns their results. */
	private static <T> List<T> race(List<Callable<T>> tasks) throws Exception {
		ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
		try {
			CountDownLatch ready = new CountDownLatch(tasks.size());
			CountDownLatch go = new CountDownLatch(1);
			List<Future<T>> futures = new ArrayList<>();
			for (Callable<T> task : tasks) {
				futures.add(executor.submit(() -> {
					ready.countDown();
					go.await();
					return task.call();
				}));
			}
			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			go.countDown();
			List<T> results = new ArrayList<>();
			for (Future<T> future : futures) {
				results.add(future.get(30, TimeUnit.SECONDS));
			}
			return results;
		}
		finally {
			executor.shutdownNow();
		}
	}

	private static String ip() {
		ThreadLocalRandom random = ThreadLocalRandom.current();
		return "10." + random.nextInt(1, 250) + "." + random.nextInt(256) + "." + random.nextInt(1, 255);
	}

	private MockHttpServletRequestBuilder nativeJson(MockHttpServletRequestBuilder request, String body, String ip) {
		return request.header(AuthTransport.TRANSPORT_HEADER, AuthTransport.NATIVE_TRANSPORT)
				.contentType(MediaType.APPLICATION_JSON).characterEncoding("UTF-8").content(body).with(remote(ip));
	}

	private static RequestPostProcessor remote(String address) {
		return request -> {
			request.setRemoteAddr(address);
			return request;
		};
	}
}
