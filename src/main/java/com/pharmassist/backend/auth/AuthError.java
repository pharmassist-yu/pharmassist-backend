package com.pharmassist.backend.auth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * Stable authentication error codes with Turkish messages (docs/authentication.md §6). Messages are fixed
 * strings: no account details, credentials, SQL or stack traces are ever included.
 */
enum AuthError {

	INVALID_REQUEST(400, "İstek geçersiz."),
	INVALID_TCKN(400, "Geçerli bir T.C. kimlik numarası girin."),
	INVALID_FULL_NAME(400, "Ad soyad 1-100 karakter olmalı ve kontrol karakteri içermemelidir."),
	INVALID_EMAIL(400, "Geçerli bir e-posta adresi girin."),
	PASSWORD_LENGTH(400, "Parola 15-128 karakter uzunluğunda olmalıdır."),
	PASSWORD_TOO_COMMON(400, "Bu parola çok yaygın veya kolay tahmin edilebilir. Lütfen başka bir parola seçin."),
	MIXED_AUTH_TRANSPORT(400, "Kimlik doğrulama yöntemi geçersiz. Çerez ve X-Auth-Token birlikte kullanılamaz."),
	CSRF_NOT_APPLICABLE(400, "Uygulama istemcileri CSRF anahtarı kullanmaz."),
	INVALID_CREDENTIALS(401, "Email veya parola hatalı."),
	UNAUTHENTICATED(401, "Bu işlem için giriş yapmanız gerekiyor."),
	SESSION_EXPIRED(401, "Oturumunuzun süresi doldu. Lütfen tekrar giriş yapın."),
	FORBIDDEN(403, "Bu işlem için yetkiniz yok."),
	TCKN_REQUIRED(403, "Profil erişimi için T.C. kimlik numarası kaydı gereklidir."),
	CSRF_INVALID(403, "Güvenlik doğrulaması başarısız oldu. Sayfayı yenileyip tekrar deneyin."),
	REGISTRATION_CONFLICT(409, "Kayıt tamamlanamadı. Bilgilerinizi kontrol edin veya giriş yapmayı deneyin."),
	TCKN_REGISTRATION_CONFLICT(409, "T.C. kimlik numarası kaydı tamamlanamadı."),
	PAYLOAD_TOO_LARGE(413, "İstek gövdesi çok büyük."),
	RATE_LIMITED(429, "Çok fazla deneme yapıldı. Lütfen daha sonra tekrar deneyin."),
	INTERNAL_ERROR(500, "Beklenmeyen bir hata oluştu."),
	AUTH_UNAVAILABLE(503, "Kimlik doğrulama hizmeti şu anda kullanılamıyor.");

	final int status;
	final String message;

	AuthError(int status, String message) {
		this.status = status;
		this.message = message;
	}

	/** Error body: {@code code}, {@code message} and, for input validation only, {@code field}. */
	record Body(String code, String message, String field) {
	}

	Body body(String field) {
		return new Body(name(), message, field);
	}

	/** Writes the error from a servlet filter, outside Spring MVC. Codes and messages contain no JSON metacharacters. */
	void write(HttpServletResponse response) throws IOException {
		response.setStatus(status);
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
		response.setHeader("X-Content-Type-Options", "nosniff");
		response.getOutputStream().write(("{\"code\":\"" + name() + "\",\"message\":\"" + message + "\",\"field\":null}")
				.getBytes(StandardCharsets.UTF_8));
	}
}
