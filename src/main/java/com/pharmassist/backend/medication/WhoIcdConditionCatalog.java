package com.pharmassist.backend.medication;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Live WHO ICD-API v2 adapter (OAuth2 client credentials, scope icdapi_access). Content is read
 * as published, in Turkish, for the reviewed MMS release only. Credentials come from the runtime
 * environment and are never logged. Every failure other than "not found" throws.
 */
public final class WhoIcdConditionCatalog implements ConditionCatalog {
	static final String CLIENT_ID = "PHARMASSIST_ICD_CLIENT_ID";
	static final String CLIENT_SECRET = "PHARMASSIST_ICD_CLIENT_SECRET";
	static final URI TOKEN_URI = URI.create("https://icdaccessmanagement.who.int/connect/token");
	static final URI API_BASE = URI.create("https://id.who.int");
	static final int MAX_OPTIONS = 20;
	/**
	 * MMS chapters 01-20 hold diseases and disorders. Chapters 21-26, V and X (symptoms, injuries,
	 * external causes, factors influencing health status such as exposures, special purposes,
	 * traditional medicine, functioning, extension codes) are not offered as conditions.
	 */
	static final Set<String> DISEASE_CHAPTERS = Set.of("01", "02", "03", "04", "05", "06", "07", "08", "09", "10",
			"11", "12", "13", "14", "15", "16", "17", "18", "19", "20");
	private static final int MAX_DEPTH = 12;

	static boolean isDiseaseChapter(String chapter) {
		return chapter != null && DISEASE_CHAPTERS.contains(chapter);
	}
	private static final int MAX_CACHED = 10_000;

	private static final Duration TIMEOUT = Duration.ofSeconds(10);
	private static final Pattern CODE = Pattern.compile("[A-Z0-9]+(?:\\.[A-Z0-9]+)?");
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final HttpClient http;
	private final URI tokenUri;
	private final URI apiBase;
	private final String basicAuth;
	private final Clock clock;
	private final Map<Long, String> chapters = new ConcurrentHashMap<>();
	private final Pattern entityUri = Pattern.compile(
			Pattern.quote("http://id.who.int/icd/release/11/" + RELEASE + "/mms/") + "([1-9][0-9]{0,18})");
	private String token;
	private Instant tokenExpiry = Instant.MIN;

	WhoIcdConditionCatalog(HttpClient http, URI tokenUri, URI apiBase, String clientId, String clientSecret, Clock clock) {
		if (clientId == null || clientId.isBlank() || clientSecret == null || clientSecret.isBlank()) {
			throw new IllegalStateException(CLIENT_ID + " and " + CLIENT_SECRET + " are required");
		}
		requireTrusted(tokenUri);
		requireTrusted(apiBase);
		this.http = http;
		this.tokenUri = tokenUri;
		this.apiBase = apiBase;
		this.basicAuth = "Basic " + Base64.getEncoder().encodeToString(
				(clientId.strip() + ":" + clientSecret.strip()).getBytes(StandardCharsets.UTF_8));
		this.clock = clock;
	}

	public static WhoIcdConditionCatalog create(String clientId, String clientSecret) {
		var http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
		return new WhoIcdConditionCatalog(http, TOKEN_URI, API_BASE, clientId, clientSecret, Clock.systemUTC());
	}

	// Only HTTPS leaves the host; plain HTTP is accepted for loopback test servers only.
	private static void requireTrusted(URI uri) {
		String host = uri.getHost();
		boolean loopback = "127.0.0.1".equals(host) || "localhost".equals(host);
		if (!"https".equals(uri.getScheme()) && !("http".equals(uri.getScheme()) && loopback)) {
			throw new IllegalStateException("ICD API endpoints must use HTTPS");
		}
	}

	@Override
	public Optional<Category> find(long conditionId, String release, String language) {
		if (conditionId <= 0 || !RELEASE.equals(release) || !LANGUAGE.equals(language)) return Optional.empty();
		var response = get("/icd/release/11/" + release + "/mms/" + conditionId);
		if (response.statusCode() == 404) return Optional.empty();
		JsonNode entity = body(response);
		if (!ConditionCatalog.uri(conditionId, release).equals(text(entity, "@id"))) return Optional.empty();
		String code = text(entity, "code");
		String classKind = text(entity, "classKind");
		JsonNode title = entity.path("title");
		String titleLanguage = text(title, "@language");
		String titleText = text(title, "@value");
		boolean stem = code != null && CODE.matcher(code).matches();
		boolean named = titleText != null && !titleText.isBlank();
		boolean disease = named && stem && "category".equals(classKind) && isDiseaseChapter(chapterOf(conditionId, entity));
		return Optional.of(new Category(conditionId, MMS, release, titleLanguage, code, classKind,
				stem, true, disease, titleText));
	}

	/**
	 * Walks the MMS parent chain (mono-hierarchical) up to the chapter. Any gap, multiple parents or
	 * unexpected node yields null, so the entry is not treated as a disease.
	 */
	private String chapterOf(long conditionId, JsonNode entity) {
		String cached = chapters.get(conditionId);
		if (cached != null) return cached;
		JsonNode node = entity;
		for (int depth = 0; depth < MAX_DEPTH; depth++) {
			JsonNode parents = node.path("parent");
			if (!parents.isArray() || parents.size() != 1 || !parents.get(0).isString()) return null;
			var parent = entityUri.matcher(parents.get(0).asString());
			if (!parent.matches()) return null;
			var response = get("/icd/release/11/" + RELEASE + "/mms/" + parent.group(1));
			if (response.statusCode() == 404) return null;
			node = body(response);
			if (!parents.get(0).asString().equals(text(node, "@id"))) return null;
			if ("chapter".equals(text(node, "classKind"))) {
				String chapter = text(node, "code");
				if (chapter == null) return null;
				if (chapters.size() >= MAX_CACHED) chapters.clear();
				chapters.put(conditionId, chapter);
				return chapter;
			}
		}
		return null;
	}

	@Override
	public List<Option> search(String query) {
		String path = "/icd/release/11/" + RELEASE + "/mms/search?q=" + URLEncoder.encode(query, StandardCharsets.UTF_8)
				+ "&flatResults=true&highlightingEnabled=false&useFlexisearch=false";
		HttpResponse<String> response = get(path);
		if (response.statusCode() != 200) {
			throw new IllegalStateException("ICD search failed");
		}
		JsonNode result = body(response);
		if (result.path("error").asBoolean(false)) throw new IllegalStateException("ICD search failed");

		JsonNode destinations = result.get("destinationEntities");
		if (destinations == null || !destinations.isArray()) {
			throw new IllegalStateException("Invalid ICD search response");
		}

		var options = new ArrayList<Option>();
		for (JsonNode row : destinations) {
			var id = entityUri.matcher(String.valueOf(text(row, "id")));
			String code = text(row, "theCode");
			String title = text(row, "title");
			// WHO's own chapter metadata decides; rows without it are dropped. Selection is re-verified via find().
			if (!isDiseaseChapter(text(row, "chapter"))) continue;
			if (!id.matches() || code == null || !CODE.matcher(code).matches() || code.startsWith("X")
					|| title == null || title.isBlank()) continue;
			long conditionId;
			try {
				conditionId = Long.parseLong(id.group(1));
			}
			catch (NumberFormatException overflow) {
				continue;
			}
			options.add(new Option(conditionId, code, title));
			if (options.size() == MAX_OPTIONS) break;
		}
		return List.copyOf(options);
	}

	private HttpResponse<String> get(String path) {
		var response = send(path, token());
		if (response.statusCode() == 401) {
			invalidate();
			response = send(path, token());
		}
		int status = response.statusCode();
		if (status != 200 && status != 404) throw new IllegalStateException("ICD API returned " + status);
		return response;
	}

	private HttpResponse<String> send(String path, String bearer) {
		var request = HttpRequest.newBuilder(apiBase.resolve(path)).timeout(TIMEOUT).GET()
				.header("Authorization", "Bearer " + bearer).header("Accept", "application/json")
				.header("Accept-Language", LANGUAGE).header("API-Version", "v2").build();
		return exchange(request);
	}

	private synchronized String token() {
		if (token != null && clock.instant().isBefore(tokenExpiry)) return token;
		var request = HttpRequest.newBuilder(tokenUri).timeout(TIMEOUT)
				.header("Authorization", basicAuth).header("Content-Type", "application/x-www-form-urlencoded")
				.header("Accept", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials&scope=icdapi_access")).build();
		var response = exchange(request);
		if (response.statusCode() != 200) throw new IllegalStateException("ICD token request returned " + response.statusCode());
		JsonNode body = body(response);
		String value = text(body, "access_token");
		long lifetime = body.path("expires_in").asLong(0);
		if (value == null || value.isBlank() || lifetime <= 0) throw new IllegalStateException("ICD token response is invalid");
		token = value;
		tokenExpiry = clock.instant().plusSeconds(Math.max(1, lifetime - 60));
		return token;
	}

	private synchronized void invalidate() {
		token = null;
		tokenExpiry = Instant.MIN;
	}

	private HttpResponse<String> exchange(HttpRequest request) {
		try {
			return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		}
		catch (IOException failure) {
			throw new IllegalStateException("ICD API is unreachable");
		}
		catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("ICD API call was interrupted");
		}
	}

	private static JsonNode body(HttpResponse<String> response) {
		try {
			JsonNode node = JSON.readTree(response.body());
			if (node == null || !node.isObject()) throw new IllegalStateException("ICD API response is not an object");
			return node;
		}
		catch (RuntimeException malformed) {
			throw new IllegalStateException("ICD API response is malformed");
		}
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node.get(field);
		return value != null && value.isString() ? value.asString() : null;
	}

	@Override public String toString() { return "WhoIcdConditionCatalog[redacted]"; }
}
