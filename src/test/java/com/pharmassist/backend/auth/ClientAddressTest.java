package com.pharmassist.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

/** IP rate-limit subjects: X-Forwarded-For is never trusted; only a configured platform-overwritten header. */
class ClientAddressTest {

	@Test
	void byDefaultOnlyTheTcpPeerIsUsedAndForwardingHeadersAreIgnored() {
		MockHttpServletRequest request = request("10.1.2.3");
		request.addHeader("X-Forwarded-For", "198.51.100.9");
		request.addHeader("Forwarded", "for=198.51.100.9");
		request.addHeader("True-Client-IP", "198.51.100.9");
		assertThat(new ClientAddress("").of(request)).isEqualTo("10.1.2.3");
	}

	@ParameterizedTest
	@ValueSource(strings = { "X-Forwarded-For", "Forwarded", "X-Real-IP", "Client-IP" })
	void spoofableHeadersCannotBeConfigured(String header) {
		assertThatThrownBy(() -> new ClientAddress(header)).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("never trusted");
	}

	@Test
	void aConfiguredPlatformHeaderIsUsedOnlyForASingleIpLiteral() {
		ClientAddress address = new ClientAddress("True-Client-IP");
		MockHttpServletRequest valid = request("10.0.0.5");
		valid.addHeader("True-Client-IP", " 203.0.113.7 ");
		valid.addHeader("X-Forwarded-For", "198.51.100.9, 203.0.113.7");
		assertThat(address.of(valid)).isEqualTo("203.0.113.7");

		MockHttpServletRequest repeated = request("10.0.0.5");
		repeated.addHeader("True-Client-IP", "203.0.113.7");
		repeated.addHeader("True-Client-IP", "198.51.100.9");
		assertThat(address.of(repeated)).isEqualTo("10.0.0.5");

		for (String invalid : new String[] { "203.0.113.7, 198.51.100.9", "example.com", "localhost", "999.1.1.1",
				"", "01.2.3.4" }) {
			MockHttpServletRequest request = request("10.0.0.5");
			request.addHeader("True-Client-IP", invalid);
			assertThat(address.of(request)).as(invalid).isEqualTo("10.0.0.5");
		}
		assertThat(address.of(request("10.0.0.5"))).isEqualTo("10.0.0.5");
	}

	@Test
	void ipv6ClientsAreLimitedPerSlash64() {
		assertThat(ClientAddress.subject("2001:db8:1:2:aaaa:bbbb:cccc:dddd")).isEqualTo("2001:db8:1:2:0:0:0:0/64");
		assertThat(ClientAddress.subject("2001:db8:1:2::1")).isEqualTo(ClientAddress.subject("2001:db8:1:2:ffff::9"));
		assertThat(ClientAddress.subject("2001:db8:1:3::1")).isNotEqualTo(ClientAddress.subject("2001:db8:1:2::1"));
		assertThat(ClientAddress.subject("::ffff:203.0.113.7")).isEqualTo("203.0.113.7");
		assertThat(ClientAddress.subject("192.0.2.1")).isEqualTo("192.0.2.1");
	}

	private static MockHttpServletRequest request(String peer) {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
		request.setRemoteAddr(peer);
		return request;
	}
}
