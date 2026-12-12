package com.pharmassist.backend.informationpresentation;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import com.pharmassist.backend.medication.MedicationCatalogRules;

/** Read-only, parameterized queries over medication data and SCRUM-111 review evidence. */
@Repository
class MedicationDetailsRepository {
    private static final String PRODUCT = """
        SELECT p.medication_id, p.product_name, %s AS validation_status, %s AS name_status,
               %s AS form_status, %s AS route_status, f.name_tr AS form_name
        FROM medication_product p
        JOIN pharmaceutical_form f ON f.form_id = p.form_id
        WHERE p.medication_id = ? AND
        """.formatted(MedicationCatalogRules.VALIDATION_STATUS, MedicationCatalogRules.NAME_STATUS,
                MedicationCatalogRules.FORM_STATUS, MedicationCatalogRules.ROUTE_STATUS)
            + MedicationCatalogRules.VISIBLE_PRODUCT;
    private static final String INGREDIENTS = """
        SELECT a.name_tr, i.strength_value, su.code AS strength_unit, i.per_value, pu.code AS per_unit,
               i.concentration_basis, %s AS verification_status
        FROM medication_active_ingredient i
        JOIN medication_product p ON p.medication_id = i.medication_id
        JOIN active_ingredient a ON a.ingredient_id = i.ingredient_id
        JOIN unit su ON su.unit_id = i.strength_unit_id
        LEFT JOIN unit pu ON pu.unit_id = i.per_unit_id
        WHERE i.medication_id = ?
        ORDER BY i.ingredient_id
        """.formatted(MedicationCatalogRules.INGREDIENT_STATUS);
    private static final String ROUTES = """
        SELECT r.name_tr
        FROM medication_route mr
        JOIN route_of_administration r ON r.route_id = mr.route_id
        WHERE mr.medication_id = ?
        ORDER BY r.name_tr, r.route_id
        """;
    // Current versions only: a superseded document is replaced by its successor in the record.
    private static final String SOURCES = """
        SELECT s.source_id, s.title, s.document_type, s.document_version_date, s.url
        FROM medication_source ms
        JOIN source_document s ON s.source_id = ms.source_id
        WHERE ms.medication_id = ? AND s.superseded_by_source_id IS NULL
        ORDER BY FIELD(s.document_type, 'SMPC_KUB', 'PIL_KT'), s.source_id
        """;

    private final JdbcTemplate jdbcTemplate;

    MedicationDetailsRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    Optional<Product> findVisibleProduct(long id) {
        return jdbcTemplate.query(PRODUCT, (row, index) -> new Product(row.getLong("medication_id"),
                row.getString("product_name"), row.getString("validation_status"), row.getString("name_status"),
                row.getString("form_status"), row.getString("route_status"), row.getString("form_name")), id)
                .stream().findFirst();
    }

    List<Ingredient> ingredients(long id) {
        return jdbcTemplate.query(INGREDIENTS, (row, index) -> new Ingredient(row.getString("name_tr"),
                MedicationCatalogRules.strength(row.getBigDecimal("strength_value"), row.getString("strength_unit"),
                        row.getBigDecimal("per_value"), row.getString("per_unit"), row.getString("concentration_basis")),
                row.getString("verification_status")), id);
    }

    List<String> routes(long id) {
        return jdbcTemplate.queryForList(ROUTES, String.class, id);
    }

    List<SourceRow> sources(long id) {
        return jdbcTemplate.query(SOURCES, (row, index) -> new SourceRow(row.getLong("source_id"),
                row.getString("title"), row.getString("document_type"),
                row.getObject("document_version_date", LocalDate.class), row.getString("url")), id);
    }

    record Product(long id, String name, String validationStatus, String nameStatus, String formStatus,
            String routeStatus, String form) { }

    record Ingredient(String name, String strength, String verificationStatus) { }

    record SourceRow(long id, String title, String documentType, LocalDate versionDate, String url) { }
}
