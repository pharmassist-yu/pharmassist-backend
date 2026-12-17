package com.pharmassist.backend.medication;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Profile selection excludes retired ingredients while keeping their identities and product links. */
@Component
public class ActiveIngredientCatalog {
	private final JdbcTemplate jdbc;

	public ActiveIngredientCatalog(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public record Ingredient(long activeIngredientId, String name) {}

	/** The selectable set is exactly the rows {@link #contains(long)} accepts, with Turkish names. */
	public List<Ingredient> list() {
		return jdbc.query("""
				SELECT ai.ingredient_id, ai.name_tr
				FROM active_ingredient ai
				LEFT JOIN active_ingredient_retirement r ON r.ingredient_id = ai.ingredient_id
				WHERE r.ingredient_id IS NULL
				ORDER BY ai.name_tr, ai.ingredient_id
				""",
				(rs, index) -> new Ingredient(rs.getLong(1), rs.getString(2)));
	}

	/** Lock the parent row so a retirement cannot be inserted between validation and the profile write. */
	public boolean contains(long id) {
		return id > 0 && jdbc.query("SELECT ingredient_id FROM active_ingredient WHERE ingredient_id=? FOR UPDATE",
				ps -> ps.setLong(1, id), (rs, index) -> rs.getLong(1)).contains(id)
				&& jdbc.query("SELECT ingredient_id FROM active_ingredient_retirement WHERE ingredient_id=? FOR SHARE",
						ps -> ps.setLong(1, id), (rs, index) -> rs.getLong(1)).isEmpty();
	}
}
