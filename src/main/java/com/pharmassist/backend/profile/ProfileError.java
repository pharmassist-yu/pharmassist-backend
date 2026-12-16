package com.pharmassist.backend.profile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * Stable health profile error codes with Turkish messages (SCRUM-133 design, "Uygulama katmanı doğrulamaları"
 * and the access rules). Messages are fixed strings: no submitted health data is ever echoed back. Requests over
 * the body limit answer the shared auth {@code PAYLOAD_TOO_LARGE}.
 */
enum ProfileError {

	INVALID_REQUEST(400, "İstek geçersiz."),
	INVALID_CATALOG_REFERENCE(400, "Seçilen kayıt kullanılamıyor."),
	DUPLICATE_PROFILE_ENTRY(409, "Bu kayıt zaten mevcut."),
	LIST_STATUS_CONFLICT(409, "Liste durumu kayıtlarla uyuşmuyor."),
	PROFILE_VERSION_CONFLICT(412, "Kayıt değişti. Güncel bilgileri tekrar alın."),
	UNSUPPORTED_MEDIA_TYPE(415, "JSON biçiminde veri gönderin."),
	PROFILE_VERSION_REQUIRED(428, "Güncel sürüm bilgisi gerekiyor."),
	PROFILE_INTERNAL_ERROR(500, "Sağlık profili işlemi tamamlanamadı."),
	PROFILE_UNAVAILABLE(503, "Sağlık profili hizmeti şu anda kullanılamıyor."),
	VALUE_NOT_ALLOWED(400, "Bu alan için izin verilmeyen bir değer girildi."),
	BIRTH_DATE_INVALID(400, "Doğum tarihi YYYY-AA-GG biçiminde geçerli bir tarih olmalı ve gelecekte olmamalıdır."),
	DOSE_PRECISION_EXCEEDED(400, "Doz en fazla 3 ondalık basamak içerebilir."),
	DOSE_OUT_OF_RANGE(400, "Doz izin verilen aralığın dışında."),
	FREQUENCY_INVALID(400, "Kullanım sıklığı bilgileri geçersiz."),
	/** Same code and message as the auth {@code UNAUTHENTICATED}. */
	UNAUTHENTICATED(401, "Bu işlem için giriş yapmanız gerekiyor."),
	TCKN_REQUIRED(403, "Profil erişimi için T.C. kimlik numarası kaydı gereklidir.");

	final int status;
	final String message;

	ProfileError(int status, String message) {
		this.status = status;
		this.message = message;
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
