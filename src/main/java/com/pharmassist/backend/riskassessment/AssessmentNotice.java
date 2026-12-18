package com.pharmassist.backend.riskassessment;

import java.util.Objects;

/**
 * The informational notice carried by every response the SCRUM-134 assessment itself writes (200, 400, 415,
 * 500 and its own 503). Shared filter answers (401, 403, 413 and the gate's 503) do not carry it; see open
 * decision #4 in docs/scrum-134-acceptance.md.
 *
 * <p>The text is a <strong>temporary draft</strong>: the team has not approved it. {@link #CURRENT} says so on
 * the wire ({@code approved=false}), so no client or report can present it as the approved wording. Approval
 * changes only {@code version}, {@code approved} and {@code text}; the contract stays the same.
 */
record AssessmentNotice(String code, String version, boolean approved, String text) {

	static final String CODE = "INFORMATIONAL_USE_ONLY";

	// TODO(SCRUM-134): replace with the team-approved wording; until then approved stays false.
	static final AssessmentNotice CURRENT = new AssessmentNotice(CODE, "draft-1", false,
			"Bu sonuç yalnızca bilgilendirme amaçlıdır ve hekim ya da eczacı değerlendirmesinin veya tıbbi kararın "
					+ "yerine geçmez. Kontrol yalnızca profilinizde kayıtlı etken madde alerjilerini bu ürünün "
					+ "katalogdaki etken maddeleriyle karşılaştırır. Yardımcı maddeler, ilaç etkileşimleri, çapraz "
					+ "reaksiyonlar ve doz değerlendirilmez. Uyarı çıkmaması ürünün sizin için güvenli olduğu anlamına "
					+ "gelmez. İlacı kullanmadan, bırakmadan veya değiştirmeden önce hekiminize ya da eczacınıza "
					+ "danışın. Nefes darlığı, yüzde şişlik veya yaygın döküntü gibi belirtilerde hemen 112'yi arayın.");

	AssessmentNotice {
		Objects.requireNonNull(code);
		Objects.requireNonNull(version);
		if (code.isBlank() || version.isBlank() || text == null || text.isBlank()) {
			throw new IllegalArgumentException("notice");
		}
	}
}
