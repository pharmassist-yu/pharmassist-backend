package com.pharmassist.backend.medication;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** V8 excipient dictionary. Retired entries stay readable in saved profiles but are not selectable. */
@Component
public class ExcipientDictionary implements ExcipientCatalog {
	private final JdbcTemplate jdbc;

	public ExcipientDictionary(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** Hold the referenced row through the transaction that saves the encrypted selection. */
	@Override
	public boolean isSelectable(long excipientId) {
		return excipientId > 0 && jdbc.query(
				"SELECT excipient_id FROM excipient WHERE excipient_id=? AND retired=FALSE FOR SHARE",
				ps -> ps.setLong(1, excipientId), (rs, index) -> rs.getLong(1)).contains(excipientId);
	}

	@Override
	public List<Option> options() {
		return jdbc.query("SELECT excipient_id, name_tr FROM excipient WHERE retired=FALSE ORDER BY name_tr, excipient_id",
				(rs, index) -> new Option(rs.getLong(1), rs.getString(2)));
	}
}
