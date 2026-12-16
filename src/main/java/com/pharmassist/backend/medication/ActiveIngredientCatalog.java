package com.pharmassist.backend.medication;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** The V2 lookup contains no per-ingredient publication flag. Product visibility is separate. */
@Component
public class ActiveIngredientCatalog {
	private final JdbcTemplate jdbc;

	public ActiveIngredientCatalog(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public record Ingredient(long activeIngredientId, String name) {}

	/** The selectable set is exactly the rows {@link #contains(long)} accepts, with Turkish names. */
	public List<Ingredient> list() {
		return jdbc.query("SELECT ingredient_id, name_tr FROM active_ingredient ORDER BY name_tr, ingredient_id",
				(rs, index) -> new Ingredient(rs.getLong(1), rs.getString(2)));
	}

	/** Hold the referenced row through the transaction that saves the encrypted selection. */
	public boolean contains(long id) {
		return id > 0 && jdbc.query("SELECT ingredient_id FROM active_ingredient WHERE ingredient_id=? FOR SHARE",
				ps -> ps.setLong(1, id), (rs, index) -> rs.getLong(1)).contains(id);
	}
}
