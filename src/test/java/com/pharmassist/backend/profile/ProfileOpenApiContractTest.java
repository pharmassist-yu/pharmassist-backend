package com.pharmassist.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** Keeps docs/openapi/profile-api.yaml in step with {@link ProfileError}. */
class ProfileOpenApiContractTest {

	private static final Path SPEC = Path.of("docs", "openapi", "profile-api.yaml");
	/** Answered by the shared security chain and filters, so they are not {@link ProfileError} constants. */
	private static final List<String> SHARED_CODES = List.of("MIXED_AUTH_TRANSPORT", "SESSION_EXPIRED", "FORBIDDEN",
			"CSRF_INVALID", "PAYLOAD_TOO_LARGE", "AUTH_UNAVAILABLE", "INTERNAL_ERROR");

	@Test
	void everyErrorCodeIsDocumentedAndNothingElse() throws IOException {
		List<String> expected = new ArrayList<>(Arrays.stream(ProfileError.values()).map(Enum::name).toList());
		expected.addAll(SHARED_CODES);
		assertThat(at(spec(), "components", "schemas", "ErrorCode", "enum")).asInstanceOf(InstanceOfAssertFactories.LIST)
				.containsExactlyInAnyOrderElementsOf(expected);
	}

	@Test
	void accessErrorExamplesMatchTheCode() throws IOException {
		Map<String, Object> spec = spec();
		assertExample(spec, "TcknRequired", ProfileError.TCKN_REQUIRED);
		assertExample(spec, "Unauthenticated", ProfileError.UNAUTHENTICATED);
		assertExample(spec, "CatalogUnavailable", ProfileError.PROFILE_UNAVAILABLE);
		for (String[] operation : new String[][] {{"/profile/catalog/conditions", "get"}, {"/profile/catalog/excipients", "get"},
				{"/profile/conditions", "post"}, {"/profile/conditions/{entryId}", "put"},
				{"/profile/allergies/excipient", "post"}, {"/profile/allergies/excipient/{entryId}", "put"}}) {
			assertThat(at(spec, "paths", operation[0], operation[1], "responses", "503").toString())
					.as(operation[0]).contains("CatalogUnavailable");
		}
		assertThat(at(spec, "components", "responses", "PayloadTooLarge", "description").toString()).contains("8192");
	}

	private static void assertExample(Map<String, Object> spec, String response, ProfileError error) {
		@SuppressWarnings("unchecked")
		Map<String, Object> body = (Map<String, Object>) at(spec, "components", "responses", response, "content",
				"application/json", "example");
		assertThat(body).containsEntry("code", error.name()).containsEntry("message", error.message)
				.containsEntry("field", null);
	}

	@SuppressWarnings("unchecked")
	static Object at(Map<String, Object> node, String... keys) {
		Object current = node;
		for (String key : keys) {
			current = ((Map<String, Object>) current).get(key);
		}
		return current;
	}

	static Map<String, Object> spec() throws IOException {
		try (InputStream input = Files.newInputStream(SPEC)) {
			return new Yaml().load(input);
		}
	}

	@Test
	void allProfileOperationsHaveSuccessSchemasAndVersionedWrites() throws IOException {
		var spec = spec();
		assertThat(at(spec, "servers").toString()).contains("/api/v1");
		Map<?, ?> paths = (Map<?, ?>) spec.get("paths");
		assertThat(paths.size()).isEqualTo(19);
		assertThat(at(spec, "paths", "/profile/risk-assessment/active-ingredient-allergy", "post", "responses", "200"))
				.isNotNull();
		for (String section : List.of("conditions", "allergies/active", "allergies/excipient", "medications")) {
			String path = "/profile/" + section;
			assertThat(at(spec, "paths", path, "get", "responses", "200")).isNotNull();
			assertThat(at(spec, "paths", path, "post", "responses", "201")).isNotNull();
			assertThat(at(spec, "paths", path + "/status", "put", "requestBody")).isNotNull();
			for (String method : List.of("put", "delete")) {
				assertThat(at(spec, "paths", path + "/{entryId}", method, "parameters").toString())
						.contains("EntryId", "EntryVersion", "IfMatch", "Csrf");
			}
		}
		assertThat(at(spec, "paths", "/profile", "get", "responses", "200")).isNotNull();
		assertThat(at(spec, "paths", "/profile/demographics", "put", "requestBody")).isNotNull();
		assertThat(at(spec, "paths", "/profile/catalog/dose-units", "get", "responses", "200")).isNotNull();
		assertThat(at(spec, "paths", "/profile/catalog/active-ingredients", "get", "responses", "200")).isNotNull();
		assertThat(at(spec, "paths", "/profile/catalog/excipients", "get", "responses", "200")).isNotNull();
		assertThat(at(spec, "paths", "/profile/catalog/conditions", "get", "parameters").toString()).contains("name=q", "required=true");
		validateLinks(spec, spec);
	}

	static void checkResponse(String path, String method, int status, byte[] json) throws IOException {
		var spec = spec();
		String ref = (String) at(spec, "paths", path, method, "responses", Integer.toString(status), "$ref");
		var response = (Map<?, ?>) at(spec, ref.substring(2).split("/"));
		var content = (Map<?, ?>) response.get("content");
		var media = (Map<?, ?>) content.get("application/json");
		checkFields(spec, (Map<?, ?>) media.get("schema"),
				new tools.jackson.databind.json.JsonMapper().readValue(json, Object.class));
	}

	// Match the exact wire keys, including nullable fields and nested list entries.
	private static void checkFields(Map<String, Object> spec, Map<?, ?> schema, Object value) {
		if (schema.get("$ref") instanceof String ref) {
			checkFields(spec, (Map<?, ?>) at(spec, ref.substring(2).split("/")), value);
		}
		else if ("array".equals(schema.get("type"))) {
			for (Object item : (List<?>) value) checkFields(spec, (Map<?, ?>) schema.get("items"), item);
		}
		else if ("object".equals(schema.get("type"))) {
			var fields = (Map<?, ?>) value;
			var properties = (Map<?, ?>) schema.get("properties");
			assertThat(fields.keySet().equals(properties.keySet())).as("Response fields match %s", properties.keySet()).isTrue();
			fields.forEach((key, field) -> checkFields(spec, (Map<?, ?>) properties.get(key), field));
		}
	}

	private static void validateLinks(Map<String, Object> spec, Object node) {
		if (node instanceof Map<?, ?> map) {
			if (map.get("$ref") instanceof String ref) {
				assertThat(ref).startsWith("#/components/");
				assertThat(at(spec, ref.substring(2).split("/"))).as(ref).isNotNull();
			}
			map.values().forEach(value -> validateLinks(spec, value));
		}
		else if (node instanceof List<?> list) {
			list.forEach(value -> validateLinks(spec, value));
		}
	}
}
