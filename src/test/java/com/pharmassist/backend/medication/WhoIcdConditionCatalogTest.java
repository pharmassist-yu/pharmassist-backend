package com.pharmassist.backend.medication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Loopback stand-in for the WHO token and ICD-API v2 endpoints. Payloads are synthetic. */
class WhoIcdConditionCatalogTest {
	private static final String ENTITY = "/icd/release/11/2026-01/mms/";
	private HttpServer server;
	private final Map<String, String> entities = new ConcurrentHashMap<>();
	private final List<String> requests = new CopyOnWriteArrayList<>();
	private final AtomicInteger tokens = new AtomicInteger();
	private volatile int forcedStatus;
	private volatile String search = "{\"error\":false,\"destinationEntities\":[]}";

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/connect/token", exchange -> {
			String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			String expected = "Basic " + Base64.getEncoder().encodeToString("client:secret".getBytes(StandardCharsets.UTF_8));
			if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))
					|| !"grant_type=client_credentials&scope=icdapi_access".equals(body)) {
				reply(exchange, 401, "{}");
				return;
			}
			reply(exchange, 200, "{\"access_token\":\"t" + tokens.incrementAndGet() + "\",\"expires_in\":3600}");
		});
		server.createContext("/icd/", exchange -> {
			var headers = exchange.getRequestHeaders();
			requests.add(exchange.getRequestURI().toString() + " " + headers.getFirst("Authorization") + " "
					+ headers.getFirst("API-Version") + " " + headers.getFirst("Accept-Language"));
			if (forcedStatus != 0) {
				int status = forcedStatus;
				if (status == 401) forcedStatus = 0;
				reply(exchange, status, "{}");
				return;
			}
			String path = exchange.getRequestURI().getPath();
			if (path.endsWith("/search")) {
				reply(exchange, 200, search);
				return;
			}
			String body = entities.get(path);
			reply(exchange, body == null ? 404 : 200, body == null ? "" : body);
		});
		server.start();
		node(900, null, "block", 901);
		node(901, "01", "chapter", 0);
		node(924, "24", "chapter", 0);
		node(925, null, "block", 924);
	}

	private void node(long id, String code, String classKind, long parent) {
		entities.put(ENTITY + id, ("{\"@id\":\"http://id.who.int/icd/release/11/2026-01/mms/%d\",\"classKind\":\"%s\""
				+ (code == null ? "" : ",\"code\":\"" + code + "\"")
				+ (parent == 0 ? ",\"parent\":[\"http://id.who.int/icd/release/11/2026-01/mms\"]"
						: ",\"parent\":[\"http://id.who.int/icd/release/11/2026-01/mms/" + parent + "\"]") + "}")
				.formatted(id, classKind));
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	private static void reply(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
		if (bytes.length > 0) exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	private URI base() {
		return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
	}

	private WhoIcdConditionCatalog catalog() {
		return new WhoIcdConditionCatalog(HttpClient.newHttpClient(), base().resolve("/connect/token"), base(),
				"client", "secret", Clock.systemUTC());
	}

	private void entity(long id, String code, String classKind, String language, String title) {
		entity(id, code, classKind, language, title, "[\"http://id.who.int/icd/release/11/2026-01/mms/900\"]");
	}

	private void entity(long id, String code, String classKind, String language, String title, String parents) {
		entities.put(ENTITY + id, """
				{"@id":"http://id.who.int/icd/release/11/2026-01/mms/%d","code":"%s","classKind":"%s",
				 "title":{"@language":"%s","@value":"%s"},"parent":%s}""".formatted(id, code, classKind, language, title, parents));
	}

	@Test
	void findReadsTheTurkishCategoryWithRequiredHeadersAndReusesTheToken() {
		entity(111, "ZZ00", "category", "tr", "Sentetik başlık");
		var catalog = catalog();
		var category = catalog.find(111, "2026-01", "tr").orElseThrow();
		assertThat(category.allowsSelection(111)).isTrue();
		assertThat(category.title()).isEqualTo("Sentetik başlık");
		assertThat(category.code()).isEqualTo("ZZ00");
		assertThat(catalog.find(111, "2026-01", "tr")).isPresent();
		assertThat(tokens).hasValue(1);
		assertThat(requests).allMatch(line -> line.endsWith("Bearer t1 v2 tr"));
	}

	@Test
	void nonCategoriesEnglishFallbackMismatchedIdsAndOtherReleasesAreNotSelectable() {
		entity(1, "ZZ0", "block", "tr", "Blok");
		entity(2, "ZZ01", "category", "en", "Fallback");
		entity(3, "XA00", "category", "tr", "Uzantı");
		entities.put(ENTITY + 4, "{\"@id\":\"http://id.who.int/icd/release/11/2026-01/mms/5\",\"code\":\"ZZ02\","
				+ "\"classKind\":\"category\",\"title\":{\"@language\":\"tr\",\"@value\":\"Başka\"}}");
		var catalog = catalog();
		assertThat(catalog.find(1, "2026-01", "tr").orElseThrow().allowsSelection(1)).isFalse();
		assertThat(catalog.find(2, "2026-01", "tr").orElseThrow().allowsSelection(2)).isFalse();
		assertThat(catalog.find(3, "2026-01", "tr").orElseThrow().allowsSelection(3)).isFalse();
		assertThat(catalog.find(4, "2026-01", "tr")).isEmpty();
		assertThat(catalog.find(9, "2026-01", "tr")).isEmpty();
		assertThat(catalog.find(1, "2025-01", "tr")).isEmpty();
		assertThat(catalog.find(1, "2026-01", "en")).isEmpty();
	}

	@Test
	void searchKeepsOnlyNumericCategoryUrisWithCodesAndEncodesTheQuery() {
		search = """
				{"error":false,"destinationEntities":[
				 {"id":"http://id.who.int/icd/release/11/2026-01/mms/101","theCode":"ZZ10","title":"Bir","chapter":"01"},
				 {"id":"http://id.who.int/icd/release/11/2026-01/mms/101/other","theCode":"ZZ1Y","title":"Diğer","chapter":"01"},
				 {"id":"http://id.who.int/icd/release/11/2026-01/mms/102","theCode":"","title":"Bölüm","chapter":"01"},
				 {"id":"http://id.who.int/icd/release/11/2025-01/mms/103","theCode":"ZZ12","title":"Eski","chapter":"01"},
				 {"id":"http://id.who.int/icd/release/11/2026-01/mms/104","theCode":"XA10","title":"Uzantı","chapter":"01"},
				 {"id":"http://id.who.int/icd/release/11/2026-01/mms/105","theCode":"ZZ13","title":"İki","chapter":"01"},
				 {"id":"http://id.who.int/icd/release/11/2026-01/mms/106","theCode":"QC90.00","title":"Maruz kalma","chapter":"24"},
				 {"id":"http://id.who.int/icd/release/11/2026-01/mms/107","theCode":"ZZ14","title":"Bölümsüz"},
				 {"id":"http://id.who.int/icd/release/11/2026-01/mms/108","theCode":"ZZ15","title":"Üç","chapter":"20"}]}""";
		var options = catalog().search("baş ağrısı&x=1");
		assertThat(options).extracting(ConditionCatalog.Option::conditionId).containsExactly(101L, 105L, 108L);
		assertThat(options.get(1).title()).isEqualTo("İki");
		assertThat(requests.getFirst()).contains("q=ba%C5%9F+a%C4%9Fr%C4%B1s%C4%B1%26x%3D1")
				.contains("flatResults=true").contains("highlightingEnabled=false");
	}

	@Test
	void onlyCategoriesUnderDiseaseChaptersOfTheWhoHierarchyAreSelectable() {
		entity(20, "QC90.00", "category", "tr", "Maruz kalma", "[\"http://id.who.int/icd/release/11/2026-01/mms/925\"]");
		entity(21, "ZZ21", "category", "tr", "Ebeveynsiz", "[]");
		entity(22, "ZZ22", "category", "tr", "İki ebeveyn", "[\"http://id.who.int/icd/release/11/2026-01/mms/900\","
				+ "\"http://id.who.int/icd/release/11/2026-01/mms/924\"]");
		entity(23, "ZZ23", "category", "tr", "Kayıp ebeveyn", "[\"http://id.who.int/icd/release/11/2026-01/mms/999\"]");
		entity(24, "ZZ24", "category", "tr", "Döngü", "[\"http://id.who.int/icd/release/11/2026-01/mms/24\"]");
		entity(25, "ZZ25", "category", "tr", "Eski sürüm ebeveyn", "[\"http://id.who.int/icd/release/11/2025-01/mms/900\"]");
		entity(26, "ZZ26", "category", "tr", "Hastalık");
		var catalog = catalog();
		for (long id = 20; id <= 25; id++) {
			var category = catalog.find(id, "2026-01", "tr").orElseThrow();
			assertThat(category.allowsSelection(id)).as("entity %d", id).isFalse();
		}
		assertThat(catalog.find(26, "2026-01", "tr").orElseThrow().allowsSelection(26)).isTrue();
		int calls = requests.size();
		assertThat(catalog.find(26, "2026-01", "tr").orElseThrow().allowsSelection(26)).isTrue();
		assertThat(requests.size() - calls).as("chapter is cached per entity").isEqualTo(1);
	}

	@Test
	void expiredTokenIsRefreshedOnceAndOutagesThrow() {
		entity(7, "ZZ07", "category", "tr", "Yedi");
		var catalog = catalog();
		forcedStatus = 401;
		assertThat(catalog.find(7, "2026-01", "tr")).isPresent();
		assertThat(tokens).hasValue(2);
		forcedStatus = 503;
		assertThatThrownBy(() -> catalog.find(7, "2026-01", "tr")).isInstanceOf(IllegalStateException.class)
				.hasMessageNotContaining("secret");
		search = "{\"error\":true}";
		forcedStatus = 0;
		assertThatThrownBy(() -> catalog.search("ağrı")).isInstanceOf(IllegalStateException.class);
		search = "not json";
		assertThatThrownBy(() -> catalog.search("ağrı")).isInstanceOf(IllegalStateException.class);
	}

@Test
void searchAcceptsAValidEmptyResult() {
search = "{\"error\":false,\"destinationEntities\":[]}";
assertThat(catalog().search("synthetic")).isEmpty();
}

@Test
void searchRejectsMissingDestinationEntities() {
search = "{\"error\":false}";
assertThatThrownBy(() -> catalog().search("synthetic"))
.isInstanceOf(IllegalStateException.class);
}

@Test
void searchRejectsNullDestinationEntities() {
search = "{\"error\":false,\"destinationEntities\":null}";
assertThatThrownBy(() -> catalog().search("synthetic"))
.isInstanceOf(IllegalStateException.class);
}

@Test
void searchRejectsNonArrayDestinationEntities() {
var catalog = catalog();
for (String value : List.of("{}", "\"unexpected\"", "123", "true")) {
search = "{\"error\":false,\"destinationEntities\":" + value + "}";
assertThatThrownBy(() -> catalog.search("synthetic"))
.as("Invalid destinationEntities: %s", value)
.isInstanceOf(IllegalStateException.class);
}
}

@Test
void searchTreatsHttp404AsUpstreamFailure() {
forcedStatus = 404;
assertThatThrownBy(() -> catalog().search("synthetic"))
.isInstanceOf(IllegalStateException.class);
}

@Test
void lookupStillTreatsHttp404AsMissingCondition() {
forcedStatus = 404;
assertThat(catalog().find(111, "2026-01", "tr")).isEmpty();
}

	@Test
	void rejectedCredentialsAndUntrustedEndpointsFailClosed() {
		var wrong = new WhoIcdConditionCatalog(HttpClient.newHttpClient(), base().resolve("/connect/token"), base(),
				"client", "other", Clock.systemUTC());
		assertThatThrownBy(() -> wrong.find(1, "2026-01", "tr")).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> new WhoIcdConditionCatalog(HttpClient.newHttpClient(),
				URI.create("http://icd.example.invalid/token"), base(), "client", "secret", Clock.systemUTC()))
				.hasMessageContaining("HTTPS");
		assertThatThrownBy(() -> WhoIcdConditionCatalog.create(" ", "secret")).isInstanceOf(IllegalStateException.class);
		assertThat(WhoIcdConditionCatalog.create("client", "secret").toString()).doesNotContain("secret");
	}

	@Test
	void beanRequiresBothCredentials() {
		// Hermetic: a developer shell or runner may hold real WHO credentials in its environment.
		var context = new ApplicationContextRunner()
				.withInitializer(app -> app.getEnvironment().getPropertySources()
						.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME))
				.withUserConfiguration(WhoIcdConfiguration.class);
		context.run(app -> assertThat(app).doesNotHaveBean(ConditionCatalog.class));
		context.withPropertyValues(WhoIcdConditionCatalog.CLIENT_ID + "=client")
				.run(app -> assertThat(app).doesNotHaveBean(ConditionCatalog.class));
		context.withPropertyValues(WhoIcdConditionCatalog.CLIENT_ID + "=client", WhoIcdConditionCatalog.CLIENT_SECRET + "=secret")
				.run(app -> assertThat(app).hasSingleBean(ConditionCatalog.class));
	}
}
