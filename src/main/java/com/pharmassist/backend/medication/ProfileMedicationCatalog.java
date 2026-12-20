package com.pharmassist.backend.medication;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Use the same reviewed product visibility as search/details, including component checks.
 * IDs are local to this dataset. No identity is inferred from names or active ingredients. */
@Component
public class ProfileMedicationCatalog {
	private static final String PRODUCT = """
			SELECT p.medication_id, p.dataset_version_id, p.product_name
			FROM medication_product p
			WHERE p.medication_id=? AND
			""" + MedicationCatalogRules.VISIBLE_PRODUCT + " FOR SHARE";
	private static final String UNITS = """
			SELECT unit_id, code FROM unit
			WHERE dimension IN ('MASS','VOLUME','AMOUNT','IU','COUNT')
			  AND factor_to_base > 0 AND CHAR_LENGTH(TRIM(code)) > 0
			""";

	private final JdbcTemplate jdbc;

	public ProfileMedicationCatalog(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public record Product(long medicationId, long datasetVersionId, String productName) {
		@Override public String toString() { return "Product[redacted]"; }
	}
	public record Unit(long doseUnitId, String code) {}

	public Optional<Product> product(long id) {
		return jdbc.query(PRODUCT, ps -> ps.setLong(1, id),
				(rs, i) -> new Product(rs.getLong(1), rs.getLong(2), rs.getString(3))).stream().findFirst();
	}

	public Optional<Unit> unit(long id) {
		return jdbc.query(UNITS + " AND unit_id=? FOR SHARE", ps -> ps.setLong(1, id),
				(rs, i) -> new Unit(rs.getLong(1), rs.getString(2))).stream().findFirst();
	}

	public List<Unit> units() {
		return jdbc.query(UNITS + " ORDER BY code, unit_id", (rs, i) -> new Unit(rs.getLong(1), rs.getString(2)));
	}
}
