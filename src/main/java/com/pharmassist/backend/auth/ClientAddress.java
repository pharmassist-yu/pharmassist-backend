package com.pharmassist.backend.auth;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The client address used as the IP rate-limit subject.
 *
 * <p>By default this is the TCP peer ({@code getRemoteAddr()}). Behind a platform edge that overwrites a single
 * client-IP header (Render's Cloudflare edge sets {@code True-Client-IP}), {@code pharmassist.auth.client-ip-header}
 * names that header. Only {@code True-Client-IP} and {@code CF-Connecting-IP} can be configured: {@code X-Forwarded-For}
 * and {@code Forwarded} are client-appendable and are never read. A missing, repeated or non-literal header value
 * falls back to the peer address, which only makes the limit stricter.
 *
 * <p>IPv6 addresses are limited per /64 prefix, because one client usually controls a whole /64.
 */
@Component
class ClientAddress {

	static final Set<String> TRUSTED_HEADERS = Set.of("true-client-ip", "cf-connecting-ip");
	private static final Pattern IPV4 = Pattern.compile(
			"(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}");
	private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]{2,45}");

	private final String header;

	ClientAddress(@Value("${pharmassist.auth.client-ip-header:}") String header) {
		String configured = header == null ? "" : header.strip();
		if (!configured.isEmpty() && !TRUSTED_HEADERS.contains(configured.toLowerCase(Locale.ROOT))) {
			throw new IllegalStateException("pharmassist.auth.client-ip-header must be empty, True-Client-IP or "
					+ "CF-Connecting-IP; X-Forwarded-For and Forwarded are never trusted");
		}
		this.header = configured.isEmpty() ? null : configured;
	}

	String of(HttpServletRequest request) {
		if (header != null) {
			Enumeration<String> values = request.getHeaders(header);
			List<String> found = values == null ? List.of() : Collections.list(values);
			if (found.size() == 1) {
				String subject = subject(found.get(0).strip());
				if (subject != null) {
					return subject;
				}
			}
		}
		String peer = subject(request.getRemoteAddr());
		return peer != null ? peer : "unknown";
	}

	/** Parses only IP literals (never a hostname, so no DNS lookup) and returns the rate-limit subject. */
	static String subject(String value) {
		if (value == null || value.isEmpty()) {
			return null;
		}
		boolean v4 = IPV4.matcher(value).matches();
		if (!v4 && !(value.indexOf(':') >= 0 && IPV6.matcher(value).matches())) {
			return null;
		}
		try {
			InetAddress address = InetAddress.getByName(value);
			if (address instanceof Inet4Address) {
				return address.getHostAddress();
			}
			if (address instanceof Inet6Address) {
				byte[] prefix = address.getAddress();
				for (int i = 8; i < prefix.length; i++) {
					prefix[i] = 0;
				}
				return InetAddress.getByAddress(prefix).getHostAddress() + "/64";
			}
		}
		catch (UnknownHostException invalid) {
			return null;
		}
		return null;
	}
}
