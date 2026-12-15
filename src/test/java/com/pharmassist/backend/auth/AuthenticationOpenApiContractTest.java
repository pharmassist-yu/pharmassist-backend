package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.yaml.snakeyaml.Yaml;

import com.pharmassist.backend.auth.AuthSessionRepository.SessionAccount;
import com.pharmassist.backend.auth.UserAccountRepository.Account;

/**
 * Detects drift between docs/openapi/authentication-api.yaml and the running authentication API. Every rule is
 * derived from the code (controller mappings, security matchers, the body-limit filter, {@link AuthError}) or
 * from real requests, never from a second copy of the document.
 */
@WebMvcTest({ AuthController.class, TcknController.class })
@Import({ AuthSecurityTestSupport.class, ClientAddress.class })
class AuthenticationOpenApiContractTest {

	private static final Path SPEC = Path.of("docs", "openapi", "authentication-api.yaml");
	private static final Set<String> HTTP_METHODS = Set.of("get", "put", "post", "delete", "options", "head",
			"patch", "trace");
	private static final Pattern BACKTICKED_CODE = Pattern.compile("`([A-Z][A-Z_]+)`");
	private static final Pattern STATUS_AND_CODE = Pattern.compile("`(\\d{3}) ([A-Z][A-Z_]+)`");

	private static Map<String, Object> spec;

	@Autowired
	MockMvc mvc;

	@Autowired
	AuthSessionRepository sessions;

	@Autowired
	AuthRequestBodyLimitFilter bodyLimit;

	@Autowired
	@Qualifier("requestMappingHandlerMapping")
	RequestMappingHandlerMapping mappings;

	@MockitoBean
	AuthService authService;

	@MockitoBean
	AuthSessionService sessionService;

	@MockitoBean
	TcknService tcknService;

	record Operation(String method, String path) {
	}

	@BeforeAll
	static void loadSpec() throws IOException {
		try (InputStream in = Files.newInputStream(SPEC)) {
			spec = new Yaml().load(in);
		}
	}

	@AfterEach
	void resetSessionLookup() {
		// A plain mock from AuthSecurityTestSupport: not reset by the framework, and shared with other slices.
		Mockito.reset(sessions);
	}

	@Test
	void theSevenOperationsAndMethodsMatchTheControllers() {
		assertThat(map(list(spec.get("servers")).get(0)).get("url")).isEqualTo("/api/v1");
		assertThat(specOperations().keySet()).hasSize(7).containsExactlyInAnyOrderElementsOf(controllerOperations().keySet());
	}

	@Test
	void requestBodiesAndMediaTypesMatchTheMappings() {
		controllerOperations().forEach((operation, mapping) -> {
			Map<String, Object> documented = specOperations().get(operation);
			HandlerMethod handler = mapping.handler();
			boolean takesBody = Arrays.stream(handler.getMethodParameters())
					.anyMatch(parameter -> parameter.hasParameterAnnotation(RequestBody.class));
			Set<String> consumes = mapping.info().getConsumesCondition().getConsumableMediaTypes().stream()
					.map(MediaType::toString).collect(Collectors.toSet());
			assertThat(documented.containsKey("requestBody")).as(operation + " requestBody").isEqualTo(takesBody);
			if (takesBody) {
				Map<String, Object> body = map(documented.get("requestBody"));
				assertThat(body.get("required")).as(operation + " requestBody.required").isEqualTo(true);
				assertThat(map(body.get("content")).keySet()).as(operation + " media types").isEqualTo(consumes);
			}
			assertThat(responses(operation).containsKey("415")).as(operation + " documents 415")
					.isEqualTo(!consumes.isEmpty());
		});
	}

	@Test
	void securityCsrfAndTransportRequirementsMatchTheSecurityRules() {
		Map<String, Object> components = map(spec.get("components"));
		Map<String, Object> schemes = map(components.get("securitySchemes"));
		assertThat(map(schemes.get("nativeToken"))).containsEntry("in", "header")
				.containsEntry("name", AuthTransport.TOKEN_HEADER);
		assertThat(map(schemes.get("webSession"))).containsEntry("in", "cookie")
				.containsEntry("name", AuthTransport.SESSION_COOKIE);
		Map<String, Object> transport = map(map(components.get("parameters")).get("AuthTransport"));
		assertThat(transport).containsEntry("in", "header").containsEntry("name", AuthTransport.TRANSPORT_HEADER);
		assertThat(map(transport.get("schema")).get("enum")).isEqualTo(List.of("native"));

		specOperations().forEach((operation, documented) -> {
			MockHttpServletRequest web = new MockHttpServletRequest(operation.method(), operation.path());
			boolean isPublic = AuthEndpoints.PUBLIC.matches(web);
			List<Object> security = list(documented.get("security"));
			if (isPublic) {
				assertThat(security).as(operation + " security").isEmpty();
			}
			else {
				assertThat(security).as(operation + " security")
						.containsExactlyInAnyOrder(Map.of("nativeToken", List.of()), Map.of("webSession", List.of()));
				assertThat(responses(operation)).as(operation + " 401").containsKey("401");
			}
			boolean csrf = AuthEndpoints.requiresCsrf(web);
			// Native clients name their transport on the public POSTs, before they hold a token.
			Set<String> expected = new TreeSet<>();
			if (csrf) {
				expected.add("CsrfToken");
			}
			if (isPublic && "POST".equals(operation.method())) {
				expected.add("AuthTransport");
			}
			assertThat(parameterRefs(documented)).as(operation + " parameters").isEqualTo(expected);
			assertThat(Optional.ofNullable(responses(operation).get("403")).map(response -> map(response).get("$ref")))
					.as(operation + " 403").isEqualTo(csrf ? Optional.of(operation.path().equals(AuthEndpoints.TCKN)
									? "#/components/responses/TcknForbidden"
									: "#/components/responses/CsrfInvalid")
							: Optional.empty());
			assertThat(responses(operation)).as(operation + " 400 mixed transport").containsKey("400");
		});
	}

	@Test
	void payloadTooLargeIsDocumentedExactlyWhereTheFilterApplies() throws Exception {
		for (Operation operation : specOperations().keySet()) {
			MockHttpServletRequest oversized = new MockHttpServletRequest(operation.method(), operation.path());
			oversized.setContent(new byte[AuthRequestBodyLimitFilter.MAX_BODY_BYTES + 1]);
			MockHttpServletResponse response = new MockHttpServletResponse();
			bodyLimit.doFilter(oversized, response, new MockFilterChain());
			assertThat(Optional.ofNullable(responses(operation).get("413")).map(r -> map(r).get("$ref")))
					.as(operation + " 413").isEqualTo(response.getStatus() == 413
							? Optional.of("#/components/responses/PayloadTooLarge") : Optional.empty());
		}
	}

	@Test
	void errorCodesExamplesAndDescriptionsMatchAuthError() throws IOException {
		Map<String, Object> schemas = map(map(spec.get("components")).get("schemas"));
		assertThat(map(schemas.get("ErrorCode")).get("enum"))
				.isEqualTo(Arrays.stream(AuthError.values()).map(Enum::name).toList());
		Set<String> documentedCodes = new TreeSet<>();
		specOperations().forEach((operation, documented) -> responses(operation).forEach((status, raw) -> {
			Map<String, Object> response = resolve(raw);
			String where = operation + " " + status;
			Matcher mentioned = BACKTICKED_CODE.matcher(String.valueOf(response.get("description")));
			while (mentioned.find()) {
				if (!isAuthError(mentioned.group(1))) {
					continue; // `POST`, `PATIENT` and other upper-case words that are not error codes
				}
				AuthError error = AuthError.valueOf(mentioned.group(1));
				assertThat(error.status).as(where + " description mentions " + error).isEqualTo(Integer.parseInt(status));
				documentedCodes.add(error.name());
			}
			for (Map<String, Object> example : examples(response)) {
				if (example.containsKey("code")) {
					AuthError error = AuthError.valueOf(String.valueOf(example.get("code")));
					assertThat(error.status).as(where + " example " + error).isEqualTo(Integer.parseInt(status));
					assertThat(example.keySet()).as(where + " example fields").containsExactlyInAnyOrder("code", "message",
							"field");
					assertThat(example.get("message")).as(where + " example message").isEqualTo(error.message);
					documentedCodes.add(error.name());
				}
			}
		}));
		// Prose such as "answers `401 INVALID_CREDENTIALS`" anywhere in the document uses the real status.
		Matcher prose = STATUS_AND_CODE.matcher(Files.readString(SPEC));
		while (prose.find()) {
			if (isAuthError(prose.group(2))) {
				assertThat(AuthError.valueOf(prose.group(2)).status).as("`" + prose.group() + "`")
						.isEqualTo(Integer.parseInt(prose.group(1)));
			}
		}
		Matcher overview = STATUS_AND_CODE.matcher(String.valueOf(map(spec.get("info")).get("description")));
		while (overview.find()) {
			if (isAuthError(overview.group(2))) {
				documentedCodes.add(overview.group(2));
			}
		}
		// Every error the API can return is documented, on an operation or in the overview, under its real status.
		assertThat(documentedCodes).containsExactlyInAnyOrderElementsOf(
				Arrays.stream(AuthError.values()).map(Enum::name).toList());
	}

	@Test
	void everyObservedStatusIsDocumentedWithNoStore() throws Exception {
		when(authService.authenticate(any(), anyString()))
				.thenReturn(new Account(7, "patient@example.com", "Test User", "$argon2id$x", "PATIENT", true));
		when(sessionService.renew(any(), any())).thenReturn(true);
		MockHttpSession session = authenticatedSession();
		Cookie cookie = new Cookie(AuthTransport.SESSION_COOKIE, "c2Vzc2lvbg");
		byte[] oversized = new byte[AuthRequestBodyLimitFilter.MAX_BODY_BYTES + 1];

		for (Operation operation : specOperations().keySet()) {
			boolean mutation = "POST".equals(operation.method())
					|| "PUT".equals(operation.method());
			boolean takesBody = specOperations().get(operation).containsKey("requestBody");
			boolean isPublic = AuthEndpoints.PUBLIC.matches(new MockHttpServletRequest(operation.method(), operation.path()));
			String body = body(operation);

			int succeeded = probe(operation, "success", validRequest(operation, session));
			assertThat(succeeded).as(operation + " success").isBetween(200, 299);
			assertThat(responses(operation).keySet().stream().filter(status -> status.startsWith("2")))
					.as(operation + " documented success").containsExactly(Integer.toString(succeeded));

			assertThat(probe(operation, "mixed transport", call(operation)
					.header(AuthTransport.TRANSPORT_HEADER, "native").cookie(cookie))).isEqualTo(400);
			if (!isPublic) {
				assertThat(probe(operation, "anonymous", call(operation)
						.header(AuthTransport.TOKEN_HEADER, "unknown-session"))).isEqualTo(401);
			}
			if (mutation) {
				assertThat(probe(operation, "web without CSRF", call(operation)
						.session(session).contentType(MediaType.APPLICATION_JSON).content(body))).isEqualTo(403);
				assertThat(probe(operation, "oversized", call(operation)
						.content(oversized).header(AuthTransport.TRANSPORT_HEADER, "native"))).isEqualTo(413);
			}
			if (takesBody) {
                MockHttpServletRequestBuilder invalidMedia =
                        call(operation)
                                .contentType(MediaType.TEXT_PLAIN)
                                .content(body);

                if (isPublic) {
                    invalidMedia.header(
                            AuthTransport.TRANSPORT_HEADER, "native");
                }
                else {
                    invalidMedia.session(session).with(csrf());
                }

                assertThat(probe(operation, "non-JSON", invalidMedia))
                        .isEqualTo(415);
			}
		}
	}

	/**
	 * 429, 500 and 503 are injected where the real code can raise them, then each observed status must be
	 * documented for that operation, and each documented one must be observable. Rate limits are consulted only
	 * by {@code AuthService.register}, {@code AuthService.authenticate}, {@code AuthSessionService.ensureWebSession}
	 * and {@code TcknService.register};
	 * every collaborator, and the session lookup of authenticated requests, can meet a storage failure.
	 */
	@Test
	void documentedRateLimitAndFailureResponsesMatchTheOperationsThatCanProduceThem() throws Exception {
		Map<Operation, Set<String>> observed = new LinkedHashMap<>();
		specOperations().keySet().forEach(operation -> observed.put(operation, new TreeSet<>()));

		AuthException refused = AuthException.rateLimited(60);
		doThrow(refused).when(authService).register(any(), anyString());
		when(authService.authenticate(any(), anyString())).thenThrow(refused);
		doThrow(refused).when(sessionService).ensureWebSession(any(), anyString());
		doThrow(refused).when(tcknService).register(anyLong(), anyString());
		probeAll(observed, "rate limited");

		stubCollaborators(new DataAccessResourceFailureException("jdbc:mysql://secret-host"));
		probeAll(observed, "storage failure in a collaborator");
		stubCollaborators(new IllegalStateException("internal detail"));
		probeAll(observed, "unexpected failure in a collaborator");

		// Authenticated requests first look up their session; that lookup can fail for every protected operation.
		for (Operation operation : specOperations().keySet()) {
			if (!isPublic(operation)) {
				MockHttpSession session = authenticatedSession();
				when(sessions.find(session.getId())).thenThrow(new DataAccessResourceFailureException("secret-host"));
				record(observed, operation, "session lookup failure", validRequest(operation, session));
			}
		}

		specOperations().forEach((operation, documented) -> {
			Set<String> failures = responses(operation).keySet().stream()
					.filter(status -> Set.of("429", "500", "503").contains(status)).collect(Collectors.toCollection(TreeSet::new));
			Set<String> expected = new TreeSet<>(failures);
			// TCKN status lookup makes /me internal failures observable.
			assertThat(observed.get(operation)).as(operation + " observed 429/500/503").isEqualTo(expected);
		});
	}

	private void stubCollaborators(RuntimeException failure) {
		Mockito.reset(authService, sessionService, tcknService);
		when(tcknService.isRegistered(7L)).thenThrow(failure);
		doThrow(failure).when(tcknService).register(anyLong(), anyString());
		doThrow(failure).when(authService).register(any(), anyString());
		when(authService.authenticate(any(), anyString())).thenThrow(failure);
		doThrow(failure).when(sessionService).ensureWebSession(any(), anyString());
		doThrow(failure).when(sessionService).revoke(any());
		when(sessionService.renew(any(), any())).thenThrow(failure);
	}

	private void probeAll(Map<Operation, Set<String>> observed, String label) throws Exception {
		for (Operation operation : specOperations().keySet()) {
			MockHttpSession session = authenticatedSession();
			record(observed, operation, label, validRequest(operation, session));
		}
	}

	/** Probes one request and keeps 429, 500 and 503 answers, after checking their body and headers. */
	private void record(Map<Operation, Set<String>> observed, Operation operation, String label,
			MockHttpServletRequestBuilder request) throws Exception {
		MockHttpServletResponse response = probeResponse(operation, label, request);
		int status = response.getStatus();
		if (status == 429 || status == 500 || status == 503) {
			String code = status == 429 ? "RATE_LIMITED" : status == 500 ? "INTERNAL_ERROR" : "AUTH_UNAVAILABLE";
			assertThat(response.getContentAsString()).as(operation + " " + label)
					.contains("\"code\":\"" + code + "\"").doesNotContain("secret-host").doesNotContain("internal detail");
			if (status == 429) {
				assertThat(response.getHeader(HttpHeaders.RETRY_AFTER)).as(operation + " Retry-After").isEqualTo("60");
				assertThat(map(resolve(responses(operation).get("429")).get("headers"))).containsKey("Retry-After");
			}
			observed.get(operation).add(Integer.toString(status));
		}
	}

	@Test
	void otherAuthPathsAreDeniedAsTheOverviewDescribes() throws Exception {
		String overview = String.valueOf(map(spec.get("info")).get("description"));
		assertThat(overview).contains("`401 UNAUTHENTICATED`", "`403 FORBIDDEN`");
		MockHttpServletResponse anonymous = mvc.perform(request(HttpMethod.GET, AuthEndpoints.BASE + "/users"))
				.andReturn().getResponse();
		assertThat(anonymous.getStatus()).isEqualTo(401);
		assertThat(anonymous.getContentAsString()).contains("\"code\":\"UNAUTHENTICATED\"");
		MockHttpServletResponse authenticated = mvc.perform(request(HttpMethod.GET, AuthEndpoints.BASE + "/users")
				.session(authenticatedSession())).andReturn().getResponse();
		assertThat(authenticated.getStatus()).isEqualTo(403);
		assertThat(authenticated.getContentAsString()).contains("\"code\":\"FORBIDDEN\"");
	}

	@Test
	void theCsrfHeaderNameMatchesTheIssuedToken() throws Exception {
		String issued = mvc.perform(request(HttpMethod.GET, AuthEndpoints.CSRF)).andReturn().getResponse()
				.getContentAsString();
		Map<String, Object> components = map(spec.get("components"));
		Object documented = map(map(map(components.get("schemas")).get("CsrfResponse")).get("properties"))
				.get("headerName");
		String headerName = String.valueOf(map(documented).get("const"));
		assertThat(issued).contains("\"headerName\":\"" + headerName + "\"");
		assertThat(map(map(components.get("parameters")).get("CsrfToken"))).containsEntry("in", "header")
				.containsEntry("name", headerName);
	}

	/** Performs the request, then checks that its status is documented for the operation and that it is not cached. */
	private int probe(Operation operation, String label, MockHttpServletRequestBuilder builder) throws Exception {
		return probeResponse(operation, label, builder).getStatus();
	}

	private MockHttpServletResponse probeResponse(Operation operation, String label, MockHttpServletRequestBuilder builder)
			throws Exception {
		MockHttpServletResponse response = mvc.perform(builder).andReturn().getResponse();
		String status = Integer.toString(response.getStatus());
		assertThat(responses(operation)).as(operation + " " + label + " answered " + status).containsKey(status);
		assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).as(operation + " " + label + " Cache-Control")
				.contains("no-store");
		Map<String, Object> documented = resolve(responses(operation).get(status));
		assertThat(map(documented.get("headers"))).as(operation + " " + status + " documents Cache-Control")
				.containsKey("Cache-Control");
		return response;
	}


    @Test
    void tcknRequestAndResponseSchemasAreStrict() {
        Operation operation = new Operation("PUT", AuthEndpoints.TCKN);

        Map<String, Object> documented = specOperations().get(operation);

        Map<String, Object> requestSchema = resolve(
                map(map(map(documented.get("requestBody"))
                        .get("content")).get("application/json"))
                        .get("schema"));

        assertThat(requestSchema)
                .containsEntry("type", "object")
                .containsEntry("additionalProperties", false);

        assertThat(list(requestSchema.get("required")))
                .containsExactly("tckn");

        Map<String, Object> requestProperties =
                map(requestSchema.get("properties"));

        assertThat(requestProperties.keySet())
                .containsExactly("tckn");

        assertThat(map(requestProperties.get("tckn")))
                .containsEntry("type", "string")
                .containsEntry("minLength", 11)
                .containsEntry("maxLength", 11)
                .containsEntry("pattern", "^[1-9][0-9]{10}$")
                .containsEntry("writeOnly", true);

        Map<String, Object> success = resolve(
                responses(operation).get("200"));

        Map<String, Object> responseSchema = resolve(
                map(map(success.get("content"))
                        .get("application/json")).get("schema"));

        assertThat(responseSchema)
                .containsEntry("type", "object")
                .containsEntry("additionalProperties", false);

        assertThat(list(responseSchema.get("required")))
                .containsExactly("tcknRegistered");

        Map<String, Object> responseProperties =
                map(responseSchema.get("properties"));

        assertThat(responseProperties.keySet())
                .containsExactly("tcknRegistered");

        assertThat(map(responseProperties.get("tcknRegistered")))
                .containsEntry("type", "boolean")
                .containsEntry("const", true);

        assertThat(responses(operation).keySet())
                .containsExactlyInAnyOrder(
                        "200", "400", "401", "403", "409",
                        "413", "415", "429", "500", "503");
    }

    @Test
    void tcknValidationAndConflictResponsesMatchContract()
            throws Exception {

        Operation operation = new Operation("PUT", AuthEndpoints.TCKN);

        MockHttpSession session = authenticatedSession();

        MockHttpServletResponse malformed = probeResponse(
                operation,
                "malformed TCKN body",
                call(operation).session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"));

        assertThat(malformed.getStatus()).isEqualTo(400);

        assertThat(malformed.getContentAsString())
                .contains("\"code\":\"INVALID_REQUEST\"");

        doThrow(new AuthException(
                AuthError.INVALID_TCKN, "tckn"))
                .when(tcknService).register(7L, "invalid");

        MockHttpServletResponse invalid = probeResponse(
                operation,
                "invalid TCKN",
                call(operation).session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tckn\":\"invalid\"}"));

        assertThat(invalid.getStatus()).isEqualTo(400);

        assertThat(invalid.getContentAsString())
                .contains("\"code\":\"INVALID_TCKN\"")
                .contains("\"field\":\"tckn\"");

        doThrow(new AuthException(
                AuthError.TCKN_REGISTRATION_CONFLICT))
                .when(tcknService).register(7L, "10000000146");

        MockHttpServletResponse conflict = probeResponse(
                operation,
                "TCKN conflict",
                validRequest(operation, session));

        assertThat(conflict.getStatus()).isEqualTo(409);

        assertThat(conflict.getContentAsString())
                .contains("\"code\":\"TCKN_REGISTRATION_CONFLICT\"")
                .doesNotContain("10000000146");
    }

	private static boolean isAuthError(String name) {
		return Arrays.stream(AuthError.values()).anyMatch(code -> code.name().equals(name));
	}

	private static boolean isPublic(Operation operation) {
		return AuthEndpoints.PUBLIC.matches(new MockHttpServletRequest(operation.method(), operation.path()));
	}

	/** Synthetic bodies; the password is "mavi bisiklet ve kırmızı kapı", escaped to keep this file ASCII. */
	private static String body(Operation operation) {
        if (operation.path().equals(AuthEndpoints.TCKN)) {
            return "{\"tckn\":\"10000000146\"}";
        }
		String password = "mavi bisiklet ve k\u0131rm\u0131z\u0131 kap\u0131";
		return operation.path().equals(AuthEndpoints.REGISTER)
				? "{\"fullName\":\"Test User\",\"email\":\"patient@example.com\",\"password\":\"" + password + "\"}"
				: "{\"email\":\"patient@example.com\",\"password\":\"" + password + "\"}";
	}

	/** A request that succeeds when nothing fails: with its body, the session for protected operations and CSRF. */
	private static MockHttpServletRequestBuilder validRequest(Operation operation, MockHttpSession session) {
		MockHttpServletRequestBuilder request = call(operation);
		if (specOperations().get(operation).containsKey("requestBody")) {
			request.contentType(MediaType.APPLICATION_JSON).content(body(operation));
		}
		if (!isPublic(operation)) {
			request.session(session);
		}
		return "POST".equals(operation.method()) || !isPublic(operation) ? request.with(csrf()) : request;
	}

	private static MockHttpServletRequestBuilder call(Operation operation) {
		return request(HttpMethod.valueOf(operation.method()), operation.path());
	}

	private MockHttpSession authenticatedSession() {
		MockHttpSession session = new MockHttpSession();
		session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
				new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated("7", null,
						List.of(new SimpleGrantedAuthority("ROLE_PATIENT")))));
		when(sessions.find(session.getId())).thenReturn(Optional.of(
				new SessionAccount(7, "patient@example.com", "Test User", "PATIENT", true, Instant.now())));
		return session;
	}

	private record Mapping(RequestMappingInfo info, HandlerMethod handler) {
	}

	private Map<Operation, Mapping> controllerOperations() {
		Map<Operation, Mapping> operations = new LinkedHashMap<>();
		mappings.getHandlerMethods().forEach((info, handler) -> {
			if (handler.getBeanType() == AuthController.class
					|| handler.getBeanType() == TcknController.class) {
				for (String path : info.getPathPatternsCondition().getPatternValues()) {
					info.getMethodsCondition().getMethods()
							.forEach(method -> operations.put(new Operation(method.name(), path), new Mapping(info, handler)));
				}
			}
		});
		return operations;
	}

	private static Map<Operation, Map<String, Object>> specOperations() {
		Map<Operation, Map<String, Object>> operations = new LinkedHashMap<>();
		map(spec.get("paths")).forEach((path, item) -> map(item).forEach((method, operation) -> {
			if (HTTP_METHODS.contains(method)) {
				operations.put(new Operation(method.toUpperCase(), String.valueOf(map(list(spec.get("servers")).get(0)).get("url")) + path), map(operation));
			}
		}));
		return operations;
	}

	private static Map<String, Object> responses(Operation operation) {
		return map(specOperations().get(operation).get("responses"));
	}

	private static Set<String> parameterRefs(Map<String, Object> operation) {
		Set<String> names = new TreeSet<>();
		for (Object parameter : list(operation.get("parameters"))) {
			String ref = String.valueOf(map(parameter).get("$ref"));
			names.add(ref.substring(ref.lastIndexOf('/') + 1));
		}
		return names;
	}

	private static List<Map<String, Object>> examples(Map<String, Object> response) {
		List<Map<String, Object>> found = new ArrayList<>();
		for (Object media : map(response.get("content")).values()) {
			Map<String, Object> content = map(media);
			if (content.get("example") instanceof Map<?, ?> example) {
				found.add(map(example));
			}
			for (Object named : map(content.get("examples")).values()) {
				found.add(map(map(named).get("value")));
			}
		}
		return found;
	}

	private static Map<String, Object> resolve(Object node) {
		Map<String, Object> value = map(node);
		if (value.get("$ref") instanceof String ref) {
			Object target = spec;
			for (String segment : ref.substring(2).split("/")) {
				target = map(target).get(segment);
			}
			return resolve(target);
		}
		return value;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> map(Object node) {
		return node == null ? Map.of() : (Map<String, Object>) node;
	}

	@SuppressWarnings("unchecked")
	private static List<Object> list(Object node) {
		return node == null ? List.of() : (List<Object>) node;
	}
}
