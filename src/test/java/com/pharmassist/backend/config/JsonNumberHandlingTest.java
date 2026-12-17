package com.pharmassist.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * SCRUM-133: the application's JsonMapper, with application.properties applied, reads untyped JSON decimals as
 * BigDecimal. Everything else other endpoints rely on stays as Jackson's default. No database is needed.
 */
@SpringBootTest(classes = JacksonAutoConfiguration.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class JsonNumberHandlingTest {

	private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
	};

	@Autowired
	JsonMapper mapper;

	@Test
	void untypedDecimalsAreReadExactlyAsBigDecimal() {
		Map<String, Object> body = mapper.readValue("{\"a\":0.1,\"b\":12.3450,\"c\":1e2}", MAP);
		assertThat(body.get("a")).isEqualTo(new BigDecimal("0.1"));
		assertThat(body.get("b")).isEqualTo(new BigDecimal("12.3450"));
		assertThat(body.get("c")).isInstanceOf(BigDecimal.class);
	}

	@Test
	void wholeNumbersStringsAndBooleansAreUnchanged() {
		Map<String, Object> body = mapper.readValue("{\"i\":5,\"l\":5000000000,\"s\":\"0.1\",\"t\":true}", MAP);
		assertThat(body.get("i")).isEqualTo(5);
		assertThat(body.get("l")).isEqualTo(5000000000L);
		assertThat(body.get("s")).isEqualTo("0.1");
		assertThat(body.get("t")).isEqualTo(true);
	}

	@Test
	void typedFieldsAndResponseWritingAreUnchanged() {
		assertThat(mapper.readValue("{\"value\":0.5}", Typed.class).value()).isEqualTo(0.5d);
		assertThat(mapper.writeValueAsString(new Typed(0.5d))).isEqualTo("{\"value\":0.5}");
		assertThat(mapper.writeValueAsString(Map.of("v", new BigDecimal("1.500")))).isEqualTo("{\"v\":1.500}");
	}

	record Typed(double value) {
	}
}
