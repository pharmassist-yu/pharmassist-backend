package com.pharmassist.backend.search;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import com.pharmassist.backend.search.MedicationSearchResponse.Item;

@Repository
class MedicationSearchRepository {
    private static final String SELECT = """
        SELECT p.medication_id, p.product_name, f.name_tr AS form_name,
               i.ingredient_id, a.name_tr AS ingredient_name, %s AS verification_status,
               i.strength_value, su.code AS strength_unit, i.per_value, pu.code AS per_unit, i.concentration_basis
        FROM medication_product p
        JOIN pharmaceutical_form f ON f.form_id = p.form_id
        LEFT JOIN medication_active_ingredient i ON i.medication_id = p.medication_id
        LEFT JOIN active_ingredient a ON a.ingredient_id = i.ingredient_id
        LEFT JOIN unit su ON su.unit_id = i.strength_unit_id
        LEFT JOIN unit pu ON pu.unit_id = i.per_unit_id
        WHERE
        """.formatted(MedicationSearchPolicy.INGREDIENT_STATUS);
    // The mock folds all Turkish I variants together; AI collation folds the other accents.
    private static final String NAME_MATCH = foldedColumn("p.product_name") + " LIKE ? ESCAPE '!'";
    private static final String INGREDIENT_MATCH = """
        EXISTS (SELECT 1 FROM medication_active_ingredient mi
                JOIN active_ingredient ma ON ma.ingredient_id = mi.ingredient_id
                WHERE mi.medication_id = p.medication_id
                  AND %s LIKE ? ESCAPE '!')
        """.formatted(foldedColumn("ma.name_tr"));
    private final JdbcTemplate jdbcTemplate;

    MedicationSearchRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    private static String foldedColumn(String column) {
        // Column names are constants above, never request input. U+FEFF is JS whitespace too.
        return "REGEXP_REPLACE(REPLACE(LOWER(" + column + "), 'ı', 'i'), '[[:space:]\uFEFF]+', ' ')"
                + " COLLATE utf8mb4_0900_ai_ci";
    }

    List<Item> find(MedicationSearchRequest request) {
        String match = request.filter() == MedicationSearchRequest.Filter.NAME ? NAME_MATCH : INGREDIENT_MATCH;
        String sql = SELECT + MedicationSearchPolicy.PRODUCT_PREDICATE + " AND " + match
                + " ORDER BY p.medication_id, i.ingredient_id";
        String pattern = MedicationSearchText.likePattern(MedicationSearchText.fold(request.query()));
        return jdbcTemplate.query(sql, statement -> statement.setString(1, pattern), result -> {
            Map<Long, Product> products = new LinkedHashMap<>();
            while (result.next()) {
                long id = result.getLong("medication_id");
                Product product = products.get(id);
                if (product == null) {
                    product = new Product(id, result.getString("product_name"), result.getString("form_name"));
                    products.put(id, product);
                }
                if (result.getObject("ingredient_id") != null) {
                    product.ingredients.add(result.getString("ingredient_name"));
                    String status = result.getString("verification_status");
                    product.statuses.add(status);
                    if ("VERIFIED".equals(status)) {
                        String strength = decimal(result.getBigDecimal("strength_value")) + " " + result.getString("strength_unit");
                        BigDecimal perValue = result.getBigDecimal("per_value");
                        boolean singleDose = "PER_UNIT_DOSE".equals(result.getString("concentration_basis"))
                                && perValue != null && perValue.compareTo(BigDecimal.ONE) == 0;
                        if (perValue != null && !singleDose)
                            strength += " / " + decimal(perValue) + " " + result.getString("per_unit");
                        product.strengths.add(strength);
                    }
                }
            }
            return products.values().stream().map(Product::item).toList();
        });
    }

    private static String decimal(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static final class Product {
        final long id;
        final String name;
        final String form;
        final List<String> ingredients = new ArrayList<>();
        final List<String> statuses = new ArrayList<>();
        final List<String> strengths = new ArrayList<>();

        Product(long id, String name, String form) {
            this.id = id;
            this.name = name;
            this.form = form;
        }

        Item item() {
            String strength = MedicationSearchPolicy.mayReturnStrength(statuses) ? String.join(" + ", strengths) : null;
            return new Item(Long.toString(id), name, List.copyOf(ingredients), strength, form);
        }
    }
}
