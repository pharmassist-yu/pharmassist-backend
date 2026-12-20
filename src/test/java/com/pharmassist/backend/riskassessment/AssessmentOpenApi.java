package com.pharmassist.backend.riskassessment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.yaml.snakeyaml.Yaml;

import tools.jackson.databind.json.JsonMapper;

/**
 * Test helper: checks a JSON value against the SCRUM-134 schemas in docs/openapi/profile-api.yaml. Supports the
 * subset the file uses ($ref, oneOf, type incl. null, enum, pattern, required, additionalProperties: false, items).
 */
final class AssessmentOpenApi {

	static final String PATH = "/profile/risk-assessment/active-ingredient-allergy";
	private static final Path SPEC = Path.of("docs", "openapi", "profile-api.yaml");
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private AssessmentOpenApi() {
	}

	static Map<String, Object> spec() {
		try (InputStream input = Files.newInputStream(SPEC)) {
			return new Yaml().load(input);
		}
		catch (IOException failure) {
			throw new IllegalStateException(failure);
		}
	}

	@SuppressWarnings("unchecked")
	static Object at(Object node, String... keys) {
		Object current = node;
		for (String key : keys) {
			current = ((Map<String, Object>) current).get(key);
		}
		return current;
	}

	static Map<?, ?> schema(Map<String, Object> spec, String name) {
		return (Map<?, ?>) at(spec, "components", "schemas", name);
	}

	/** The response schema documented for this status of the assessment operation. */
	static Map<?, ?> responseSchema(Map<String, Object> spec, int status) {
		Map<?, ?> response = resolve(spec, (Map<?, ?>) at(spec, "paths", PATH, "post", "responses", Integer.toString(status)));
		return (Map<?, ?>) at(response, "content", "application/json", "schema");
	}

	static void assertMatches(Map<String, Object> spec, Map<?, ?> schema, byte[] json) {
		assertMatches(spec, schema, JSON.readValue(json, Object.class));
	}

	static void assertMatches(Map<String, Object> spec, Map<?, ?> schema, Object value) {
		String problem = check(spec, schema, value, "$");
		if (problem != null) {
			fail(problem);
		}
	}

	static void assertExampleMatches(Map<String, Object> spec, String responseName) {
		Map<?, ?> response = (Map<?, ?>) at(spec, "components", "responses", responseName);
		Map<?, ?> media = (Map<?, ?>) at(response, "content", "application/json");
		assertThat(media.get("example")).as(responseName + " example").isNotNull();
		assertMatches(spec, (Map<?, ?>) media.get("schema"), media.get("example"));
	}

	private static Map<?, ?> resolve(Map<String, Object> spec, Map<?, ?> node) {
		Map<?, ?> current = node;
		while (current.get("$ref") instanceof String ref) {
			assertThat(ref).startsWith("#/components/");
			current = (Map<?, ?>) at(spec, ref.substring(2).split("/"));
			assertThat(current).as(ref).isNotNull();
		}
		return current;
	}

	/** null when the value matches, else a description of the first mismatch. */
	private static String check(Map<String, Object> spec, Map<?, ?> raw, Object value, String where) {
		Map<?, ?> schema = resolve(spec, raw);
		if (schema.get("oneOf") instanceof List<?> options) {
			int matches = 0;
			String last = null;
			for (Object option : options) {
				String problem = check(spec, (Map<?, ?>) option, value, where);
				if (problem == null) matches++;
				else last = problem;
			}
			return matches == 1 ? null : where + ": matches " + matches + " oneOf options (" + last + ")";
		}
		Object type = schema.get("type");
		if (type != null) {
			List<?> types = type instanceof List<?> list ? list : List.of(type);
			if (types.stream().noneMatch(t -> hasType(String.valueOf(t), value))) {
				return where + ": expected " + types + " but was " + value;
			}
		}
		if (schema.get("enum") instanceof List<?> values && !values.contains(value)) {
			return where + ": " + value + " not in " + values;
		}
		if (value instanceof String text && schema.get("pattern") instanceof String pattern
				&& !Pattern.compile(pattern).matcher(text).find()) {
			return where + ": " + text + " does not match " + pattern;
		}
		if (value instanceof List<?> items && schema.get("items") instanceof Map<?, ?> itemSchema) {
			for (int i = 0; i < items.size(); i++) {
				String problem = check(spec, itemSchema, items.get(i), where + "[" + i + "]");
				if (problem != null) return problem;
			}
		}
		if (value instanceof Map<?, ?> object) {
			Map<?, ?> properties = schema.get("properties") instanceof Map<?, ?> p ? p : Map.of();
			if (schema.get("required") instanceof List<?> required) {
				for (Object name : required) {
					if (!object.containsKey(name)) return where + ": missing " + name;
				}
			}
			if (Boolean.FALSE.equals(schema.get("additionalProperties"))) {
				for (Object name : object.keySet()) {
					if (!properties.containsKey(name)) return where + ": undocumented " + name;
				}
			}
			for (var entry : object.entrySet()) {
				if (properties.get(entry.getKey()) instanceof Map<?, ?> property) {
					String problem = check(spec, property, entry.getValue(), where + "." + entry.getKey());
					if (problem != null) return problem;
				}
			}
		}
		return null;
	}

	private static boolean hasType(String type, Object value) {
		return switch (type) {
			case "null" -> value == null;
			case "string" -> value instanceof String;
			case "boolean" -> value instanceof Boolean;
			case "integer" -> value instanceof Integer || value instanceof Long || value instanceof java.math.BigInteger;
			case "number" -> value instanceof Number;
			case "array" -> value instanceof List<?>;
			case "object" -> value instanceof Map<?, ?>;
			default -> false;
		};
	}
}
