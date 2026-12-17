package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileError.*;
import static com.pharmassist.backend.profile.ProfileRecords.*;
import static com.pharmassist.backend.profile.ProfileResponse.*;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.*;

import com.pharmassist.backend.auth.ProfileEndpoints;
import com.pharmassist.backend.medication.ConditionCatalog;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping(ProfileEndpoints.BASE)
public class ProfileController {
	private static final String LIST = "/{section:conditions|medications}";
	private static final String ALLERGY = "/allergies/{section:active|excipient}";
	private static final String ENTRY = "/{entryId}";
	private static final String STATUS = "/status";
	private static final String CONDITION_SEARCH = "/catalog/conditions";
	private static final String EXCIPIENT_OPTIONS = "/catalog/excipients";
	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
			.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
	private static final TypeReference<Map<String, Object>> BODY = new TypeReference<>() {};

	private final ProfileReadService reader;
	private final ProfileDemographicsService demographics;
	private final ProfileListService lists;
	private final ProfileMedicationService medicines;

	private final ProfileCatalogResolver catalogs;

	ProfileController(ProfileReadService reader, ProfileDemographicsService demographics,
			ProfileListService lists, ProfileMedicationService medicines, ProfileCatalogResolver catalogs) {
		this.reader = reader;
		this.demographics = demographics;
		this.lists = lists;
		this.medicines = medicines;
		this.catalogs = catalogs;
	}

	@ModelAttribute
	void validateRequest(HttpServletRequest request) throws IOException {
		if ("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod())) {
			// Section counters can coincide across patients. They also do not change on birthdays.
			// Never let MVC revalidate a cached health response with a write precondition token.
			if (request.getHeader(HttpHeaders.IF_NONE_MATCH) != null || request.getContentLengthLong() > 0
					|| request.getInputStream().read() != -1) throw invalid();
		}
		// Condition search takes exactly one q value, excipient options at most one. Every other path takes none.
		var parameters = request.getParameterMap();
		boolean singleQ = parameters.size() == 1 && parameters.get("q") != null && parameters.get("q").length == 1;
		if (isSearch(request, CONDITION_SEARCH)) {
			if (!singleQ) throw invalid();
		}
		else if (isSearch(request, EXCIPIENT_OPTIONS)) {
			if (!singleQ && (request.getQueryString() != null || !parameters.isEmpty())) throw invalid();
		}
		else if (request.getQueryString() != null || !parameters.isEmpty()) throw invalid();
	}

	@GetMapping
	ResponseEntity<ProfileResponse> profile() {
		return ok().body(reader.read());
	}

	@GetMapping("/catalog/dose-units")
	ResponseEntity<?> units() {
		return ok().body(medicines.units());
	}

	@GetMapping("/catalog/active-ingredients")
	ResponseEntity<?> activeIngredients() {
		return ok().body(catalogs.activeIngredients());
	}

	@GetMapping(EXCIPIENT_OPTIONS)
	ResponseEntity<?> excipients(HttpServletRequest request) {
		String q = request.getParameter("q");
		return ok().body(q == null ? catalogs.excipients() : catalogs.excipients(q));
	}

	record ConditionOption(long conditionId, String code, String title, String uri) {}
	record ConditionOptions(String release, String language, String attribution, java.util.List<ConditionOption> items) {}

	@GetMapping(CONDITION_SEARCH)
	ResponseEntity<ConditionOptions> conditionOptions(HttpServletRequest request) {
		var items = catalogs.conditions(request.getParameter("q")).stream()
				.map(o -> new ConditionOption(o.conditionId(), o.code(), o.title(),
						ConditionCatalog.uri(o.conditionId(), ConditionCatalog.RELEASE))).toList();
		return ok().body(new ConditionOptions(ConditionCatalog.RELEASE, ConditionCatalog.LANGUAGE,
				ConditionCatalog.ATTRIBUTION, items));
	}

	private static boolean isSearch(HttpServletRequest request, String path) {
		return ("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod()))
				&& (request.getContextPath() + ProfileEndpoints.BASE + path).equals(request.getRequestURI());
	}

	@GetMapping("/demographics")
	ResponseEntity<Personal> demographics() {
		return personal(demographics.read());
	}

	@PutMapping("/demographics")
	ResponseEntity<Personal> save(HttpServletRequest request) {
		return personal(demographics.update(version(request), body(request)));
	}

	@GetMapping({LIST, ALLERGY})
	ResponseEntity<Items> list(@PathVariable String section) {
		return items(200, lists.list(kind(section)));
	}

	@PostMapping({LIST, ALLERGY})
	ResponseEntity<Items> add(@PathVariable String section, HttpServletRequest request) {
		Kind kind = kind(section);
		long version = version(request);
		Map<String, Object> input = body(request);
		return items(201, kind == Kind.MEDICATION ? medicines.add(version, input) : lists.add(kind, version, input));
	}

	@PutMapping({LIST + ENTRY, ALLERGY + ENTRY})
	ResponseEntity<Items> update(@PathVariable String section, @PathVariable String entryId, HttpServletRequest request) {
		Kind kind = kind(section);
		long version = version(request);
		long revision = entryVersion(request);
		UUID id = id(entryId);
		Map<String, Object> input = body(request);
		return items(200, kind == Kind.MEDICATION ? medicines.update(version, id, revision, input)
				: lists.update(kind, version, id, revision, input));
	}

	@DeleteMapping({LIST + ENTRY, ALLERGY + ENTRY})
	ResponseEntity<Items> delete(@PathVariable String section, @PathVariable String entryId, HttpServletRequest request)
			throws IOException {
		if (request.getInputStream().read() != -1) throw invalid();
		return items(200, lists.delete(kind(section), version(request), id(entryId), entryVersion(request)));
	}

	@PutMapping({LIST + STATUS, ALLERGY + STATUS})
	ResponseEntity<Items> status(@PathVariable String section, HttpServletRequest request) {
		long version = version(request);
		var input = body(request);
		ProfileInput.requireExactly(input, Set.of("status"));
		Status status = ProfileInput.optionalConstant(input, "status", Status.class);
		if (status == null || status == Status.PRESENT) throw new ProfileInputException(VALUE_NOT_ALLOWED, "status");
		return items(200, lists.declare(kind(section), version, status));
	}

	private static Kind kind(String section) {
		return switch (section) {
			case "conditions" -> Kind.CONDITION;
			case "active" -> Kind.ACTIVE;
			case "excipient" -> Kind.EXCIPIENT;
			case "medications" -> Kind.MEDICATION;
			default -> throw invalid();
		};
	}

	// The body filter already capped the stream. Avoid logging a decoded health-data Map via MVC.
	private static Map<String, Object> body(HttpServletRequest request) {
		String type = request.getContentType();
		if (type == null || !"application/json".equalsIgnoreCase(type.split(";", 2)[0].trim())) {
			throw new ProfileInputException(UNSUPPORTED_MEDIA_TYPE);
		}
		try {
			var result = JSON.readValue(request.getInputStream(), BODY);
			if (result == null) throw invalid();
			return result;
		}
		catch (RuntimeException | IOException malformed) {
			throw invalid();
		}
	}

	private static UUID id(String value) {
		try {
			UUID id = UUID.fromString(value);
			if (!id.toString().equalsIgnoreCase(value)) throw invalid();
			return id;
		}
		catch (IllegalArgumentException malformed) {
			throw invalid();
		}
	}

	private static long version(HttpServletRequest request) {
		String tag = header(request, HttpHeaders.IF_MATCH);
		if (!tag.matches("\"(0|[1-9][0-9]{0,18})\"")) throw invalid();
		return number(tag.substring(1, tag.length() - 1));
	}

	private static long entryVersion(HttpServletRequest request) {
		String value = header(request, "X-Entry-Version");
		if (!value.matches("[1-9][0-9]{0,18}")) throw invalid();
		return number(value);
	}

	private static long number(String text) {
		try { return Long.parseLong(text); }
		catch (NumberFormatException outsideLong) { throw invalid(); }
	}

	private static String header(HttpServletRequest request, String name) {
		var values = Collections.list(request.getHeaders(name));
		if (values.isEmpty()) throw new ProfileInputException(PROFILE_VERSION_REQUIRED);
		if (values.size() != 1) throw invalid();
		return values.getFirst();
	}

	private static ProfileInputException invalid() { return new ProfileInputException(INVALID_REQUEST); }

	private static ResponseEntity.BodyBuilder ok() {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON);
	}

	private static ResponseEntity<Personal> personal(ProfileDemographicsService.View view) {
		return ok().eTag("\"" + view.version() + "\"").body(Personal.from(view));
	}

	private static ResponseEntity<Items> items(int status, Snapshot list) {
		return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON)
				.eTag("\"" + list.version() + "\"").body(Items.from(list));
	}

	record ErrorBody(String code, String message, String field) {}

	private static ResponseEntity<ErrorBody> error(ProfileError code, String field) {
		return ResponseEntity.status(code.status).cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON)
				.body(new ErrorBody(code.name(), code.message, field));
	}

	@ExceptionHandler(ProfileInputException.class)
	ResponseEntity<ErrorBody> rejected(ProfileInputException failure) {
		return error(failure.error, failure.field);
	}

	@ExceptionHandler(ProfileStorageException.class)
	ResponseEntity<ErrorBody> storage(ProfileStorageException failure) {
		return switch (failure.reason) {
			case CONFLICT -> error(PROFILE_VERSION_CONFLICT, null);
			case DUPLICATE -> error(DUPLICATE_PROFILE_ENTRY, null);
			case INVALID_STATE -> error(LIST_STATUS_CONFLICT, null);
			case INVALID_PRODUCT -> error(INVALID_CATALOG_REFERENCE, "medicationId");
			case INVALID_UNIT -> error(INVALID_CATALOG_REFERENCE, "doseUnitId");
			case INVALID_REFERENCE -> error(INVALID_CATALOG_REFERENCE, null);
			case DENIED -> error(TCKN_REQUIRED, null);
			case CORRUPT -> error(PROFILE_INTERNAL_ERROR, null);
			case CATALOG_UNAVAILABLE, POLICY_UNAVAILABLE, UNAVAILABLE -> error(PROFILE_UNAVAILABLE, null);
		};
	}

	@ExceptionHandler({DataAccessException.class, TransactionException.class})
	ResponseEntity<ErrorBody> unavailable() { return error(PROFILE_UNAVAILABLE, null); }

	@ExceptionHandler(Exception.class)
	ResponseEntity<ErrorBody> unexpected() { return error(PROFILE_INTERNAL_ERROR, null); }
}
