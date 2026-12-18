package com.pharmassist.backend.riskassessment;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.pharmassist.backend.medication.MedicationCatalogRules;
import com.pharmassist.backend.riskassessment.ActiveAllergyAssessmentResponse.Source;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.AllergyReference;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.Component;
import com.pharmassist.backend.riskassessment.ActiveAllergyRules.Product;

/**
 * Read-only, parameterized catalog queries for SCRUM-134. Visibility and effective statuses are the shared
 * SCRUM-111/112 rules in {@link MedicationCatalogRules}; nothing here re-derives them. Stored data is never
 * changed. A component's source counts only when it is the current (not superseded) KÜB.
 */
@Repository
class AssessmentCatalogRepository {

	private static final String PRODUCT = """
			SELECT p.medication_id, p.product_name, p.dataset_version_id, %s AS validation_status
			FROM medication_product p
			WHERE p.medication_id = ? AND
			""".formatted(MedicationCatalogRules.VALIDATION_STATUS) + MedicationCatalogRules.VISIBLE_PRODUCT;

	private static final String COMPONENTS = """
			SELECT i.ingredient_id, a.name_tr, a.moiety_ingredient_id, m.moiety_ingredient_id AS moiety_of_moiety,
			       %s AS verification_status, s.source_id, s.title, s.url, i.source_section
			FROM medication_active_ingredient i
			JOIN medication_product p ON p.medication_id = i.medication_id
			JOIN active_ingredient a ON a.ingredient_id = i.ingredient_id
			LEFT JOIN active_ingredient m ON m.ingredient_id = a.moiety_ingredient_id
			LEFT JOIN source_document s ON s.source_id = i.source_id
			     AND s.document_type = 'SMPC_KUB' AND s.superseded_by_source_id IS NULL
			WHERE i.medication_id = ?
			ORDER BY i.ingredient_id
			""".formatted(MedicationCatalogRules.INGREDIENT_STATUS);

	private static final String REFERENCES = """
			SELECT a.ingredient_id, a.moiety_ingredient_id, m.moiety_ingredient_id AS moiety_of_moiety,
			       r.ingredient_id IS NOT NULL AS retired
			FROM active_ingredient a
			LEFT JOIN active_ingredient m ON m.ingredient_id = a.moiety_ingredient_id
			LEFT JOIN active_ingredient_retirement r ON r.ingredient_id = a.ingredient_id
			WHERE a.ingredient_id IN (%s)
			""";

	/** Shown on the wire as in the medication details API. */
	static final String KUB = "KÜB";

	private final JdbcTemplate jdbc;
	private final TransactionTemplate readOnly;

	AssessmentCatalogRepository(JdbcTemplate jdbc, PlatformTransactionManager manager) {
		this.jdbc = jdbc;
		this.readOnly = new TransactionTemplate(manager);
		readOnly.setReadOnly(true);
		readOnly.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
	}

	/** The product and its components from one consistent read; empty when unknown or not visible. */
	Optional<Product> visibleProduct(long medicationId) {
		return readOnly.execute(status -> {
			var rows = jdbc.query(PRODUCT, (rs, i) -> new ProductRow(rs.getLong("medication_id"),
					rs.getString("product_name"), rs.getLong("dataset_version_id"),
					"VERIFIED".equals(rs.getString("validation_status"))), medicationId);
			if (rows.isEmpty()) {
				return Optional.<Product>empty();
			}
			ProductRow row = rows.getFirst();
			List<Component> components = jdbc.query(COMPONENTS, (rs, i) -> {
				long sourceId = rs.getLong("source_id");
				Source source = rs.wasNull() ? null : new Source(Long.toString(sourceId), KUB, rs.getString("title"),
						rs.getString("url"), rs.getString("source_section"));
				return new Component(rs.getLong("ingredient_id"), rs.getString("name_tr"),
						nullableLong(rs, "moiety_ingredient_id"), nullableLong(rs, "moiety_of_moiety"),
						"VERIFIED".equals(rs.getString("verification_status")), source);
			}, medicationId);
			return Optional.of(new Product(row.id(), row.name(), row.datasetVersionId(), row.recordVerified(), components));
		});
	}

	/** Catalog entries for the given ids; ids not in the catalog are absent from the result. */
	Map<Long, AllergyReference> references(Collection<Long> ingredientIds) {
		Map<Long, AllergyReference> result = new HashMap<>();
		if (ingredientIds.isEmpty()) {
			return result;
		}
		// Only the number of placeholders comes from the input; values are bound.
		String sql = REFERENCES.formatted(String.join(",", java.util.Collections.nCopies(ingredientIds.size(), "?")));
		jdbc.query(sql, rs -> {
			long id = rs.getLong("ingredient_id");
			result.put(id, new AllergyReference(id, nullableLong(rs, "moiety_ingredient_id"),
					nullableLong(rs, "moiety_of_moiety"), rs.getBoolean("retired")));
		}, ingredientIds.toArray());
		return result;
	}

	private record ProductRow(long id, String name, long datasetVersionId, boolean recordVerified) {}

	private static Long nullableLong(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
		long value = rs.getLong(column);
		return rs.wasNull() ? null : value;
	}
}
