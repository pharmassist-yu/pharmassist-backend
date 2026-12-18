package com.pharmassist.backend.riskassessment;

import java.io.IOException;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pharmassist.backend.auth.ProfileEndpoints;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Reason;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /api/v1/profile/risk-assessment/active-ingredient-allergy} (SCRUM-134).
 *
 * <p>Session, PATIENT role, CSRF and verified TCKN are enforced before this controller by the shared security
 * chain and {@code ProfileAccessFilter}; their 401/403 bodies are the shared ones. Every answer from here,
 * 200, 400, 415, 500 and 503, carries the informational {@link AssessmentNotice}. The body is decoded by hand,
 * like the other profile endpoints, so MVC never logs a decoded health-data request.
 */
@RestController
class ActiveAllergyAssessmentController {

	private static final Log log = LogFactory.getLog(ActiveAllergyAssessmentController.class);

	/** A valid body is under 60 bytes; larger ones are refused before decoding. */
	static final int MAX_BODY_BYTES = 1_024;

	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
			.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
	private static final TypeReference<Map<String, Object>> BODY = new TypeReference<>() {};

	private final ActiveAllergyAssessmentService service;

	ActiveAllergyAssessmentController(ActiveAllergyAssessmentService service) {
		this.service = service;
	}

	@PostMapping(ProfileEndpoints.ACTIVE_ALLERGY_ASSESSMENT)
	ResponseEntity<ActiveAllergyAssessmentResponse> assess(HttpServletRequest request) throws IOException {
		String type = request.getContentType();
		if (type == null || !"application/json".equalsIgnoreCase(type.split(";", 2)[0].trim())) {
			throw new UnsupportedType();
		}
		if (request.getQueryString() != null || !request.getParameterMap().isEmpty()) {
			throw new ActiveAllergyAssessmentRequest.Invalid(null);
		}
		byte[] bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
		if (bytes.length > MAX_BODY_BYTES) {
			throw new ActiveAllergyAssessmentRequest.Invalid(null);
		}
		Map<String, Object> body;
		try {
			body = JSON.readValue(bytes, BODY);
		}
		catch (RuntimeException malformed) {
			throw new ActiveAllergyAssessmentRequest.Invalid(null);
		}
		var response = service.assess(ActiveAllergyAssessmentRequest.parse(body));
		boolean unavailable = response.reason() == Reason.CATALOG_UNAVAILABLE
				|| response.reason() == Reason.PROFILE_UNAVAILABLE;
		return ResponseEntity.status(unavailable ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.OK)
				.cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON).body(response);
	}

	/** Error body: the shared profile {@code code/message/field} shape, plus the notice. */
	record ErrorBody(String code, String message, String field, AssessmentNotice notice) {}

	static final String INVALID_REQUEST_MESSAGE = "İstek geçersiz.";
	static final String UNSUPPORTED_MEDIA_TYPE_MESSAGE = "JSON biçiminde veri gönderin.";
	static final String INTERNAL_ERROR_MESSAGE = "Değerlendirme tamamlanamadı.";

	@ExceptionHandler(ActiveAllergyAssessmentRequest.Invalid.class)
	ResponseEntity<ErrorBody> invalid(ActiveAllergyAssessmentRequest.Invalid failure) {
		return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", INVALID_REQUEST_MESSAGE, failure.field);
	}

	@ExceptionHandler(UnsupportedType.class)
	ResponseEntity<ErrorBody> unsupported() {
		return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", UNSUPPORTED_MEDIA_TYPE_MESSAGE, null);
	}

	/** Logs the exception's class name only, never the exception, its message or the request. */
	@ExceptionHandler(Exception.class)
	ResponseEntity<ErrorBody> unexpected(Exception failure) {
		log.error("Unexpected risk assessment failure: " + failure.getClass().getName());
		return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", INTERNAL_ERROR_MESSAGE, null);
	}

	private static ResponseEntity<ErrorBody> error(HttpStatus status, String code, String message, String field) {
		return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON)
				.body(new ErrorBody(code, message, field, AssessmentNotice.CURRENT));
	}

	static final class UnsupportedType extends RuntimeException {
		private static final long serialVersionUID = 1L;
		UnsupportedType() { super("UNSUPPORTED_MEDIA_TYPE", null, false, false); }
	}
}
