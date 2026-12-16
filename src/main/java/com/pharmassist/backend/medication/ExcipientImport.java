package com.pharmassist.backend.medication;

import java.net.URI;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * SCRUM-133 FR-1.4: load a reviewed excipient list into the V8 dictionary. Not a bean and never run
 * automatically. {@link #plan} is a pure dry run; {@link #apply} writes one plan in a single transaction.
 *
 * <p>Input is UTF-8 CSV with the header {@link #HEADER}, one row per KÜB 6.1 text and document.
 * The whole file is refused while any row is still {@code PENDING_REVIEW}: an incomplete review is
 * never partly loaded. {@code REJECTED} rows are skipped. Nothing is matched or merged automatically.
 * Existing entries are never changed: a different Turkish name, parent or a retired entry is a conflict.
 */
public final class ExcipientImport {
	public static final List<String> HEADER = List.of(
			"standard_name", "name_tr", "parent_standard_name", "source_text", "kub_url", "reviewer_decision");
	static final int MAX_LENGTH = 255;
	private static final Locale TURKISH = Locale.forLanguageTag("tr");

	public record Entry(String standardName, String nameTr, String parentStandardName) {}
	public record Source(String standardName, String sourceText, String kubUrl) {}
	/** Entries are ordered so that every parent precedes its children. */
	public record Plan(List<Entry> entries, List<Source> sources, int rejectedRows, List<String> errors) {
		public boolean importable() {
			return errors.isEmpty() && !entries.isEmpty();
		}
	}
	public record Result(int insertedEntries, int existingEntries, int insertedSources, int existingSources) {}

	public static final class ImportException extends IllegalStateException {
		ImportException(String message) {
			super(message);
		}
	}

	private ExcipientImport() {
	}

	public static Plan plan(String csv) {
		List<String> errors = new ArrayList<>();
		List<List<String>> rows;
		try {
			rows = parse(Objects.requireNonNull(csv).startsWith("﻿") ? csv.substring(1) : csv);
		}
		catch (IllegalArgumentException malformed) {
			return new Plan(List.of(), List.of(), 0, List.of(malformed.getMessage()));
		}
		if (rows.isEmpty() || !rows.get(0).equals(HEADER)) {
			return new Plan(List.of(), List.of(), 0, List.of("header must be " + String.join(",", HEADER)));
		}
		Map<String, Entry> entries = new LinkedHashMap<>();
		Map<String, String> foldedNames = new HashMap<>();
		Map<String, String> foldedStandard = new HashMap<>();
		Map<String, String> sourceOwner = new HashMap<>();
		List<Source> sources = new ArrayList<>();
		int rejected = 0;
		for (int index = 1; index < rows.size(); index++) {
			List<String> row = rows.get(index);
			String line = "row " + (index + 1) + ": ";
			if (row.size() != HEADER.size()) {
				errors.add(line + "expected " + HEADER.size() + " columns");
				continue;
			}
			String decision = row.get(5).strip();
			if (decision.equals("REJECTED")) {
				rejected++;
				continue;
			}
			if (!decision.equals("APPROVED")) {
				errors.add(line + (decision.equals("PENDING_REVIEW") ? "review is not complete"
						: "reviewer_decision must be APPROVED, REJECTED or PENDING_REVIEW"));
				continue;
			}
			String standard = text(row.get(0), "standard_name", line, errors);
			String name = text(row.get(1), "name_tr", line, errors);
			String parent = row.get(2).isBlank() ? null : text(row.get(2), "parent_standard_name", line, errors);
			String sourceText = text(row.get(3), "source_text", line, errors);
			String url = url(row.get(4), line, errors);
			if (standard == null || name == null || sourceText == null || url == null || (parent == null && !row.get(2).isBlank())) {
				continue;
			}
			if (standard.equals(parent)) {
				errors.add(line + "an entry cannot be its own parent");
				continue;
			}
			Entry entry = new Entry(standard, name, parent);
			Entry known = entries.putIfAbsent(standard, entry);
			if (known != null && !known.equals(entry)) {
				errors.add(line + "standard_name has a different name_tr or parent in another row");
				continue;
			}
			String sameStandard = foldedStandard.putIfAbsent(standard.toLowerCase(TURKISH), standard);
			String sameName = foldedNames.putIfAbsent(name.toLowerCase(TURKISH), standard);
			if ((sameStandard != null && !sameStandard.equals(standard)) || (sameName != null && !sameName.equals(standard))) {
				errors.add(line + "differs from another entry only by letter case; resolve the ambiguity in review");
				continue;
			}
			String key = url + "\n" + sourceText;
			String owner = sourceOwner.putIfAbsent(key, standard);
			if (owner != null) {
				errors.add(line + (owner.equals(standard) ? "duplicate source row" : "the same source text is mapped to two entries"));
				continue;
			}
			sources.add(new Source(standard, sourceText, url));
		}
		List<Entry> ordered = order(entries, errors);
		if (!errors.isEmpty()) return new Plan(List.of(), List.of(), rejected, List.copyOf(errors));
		if (ordered.isEmpty()) errors.add("no APPROVED rows");
		return new Plan(ordered, List.copyOf(sources), rejected, List.copyOf(errors));
	}

	/** Writes a valid plan in one transaction. Any conflict rolls back every row of the plan. */
	public static Result apply(Plan plan, long datasetVersionId, JdbcTemplate jdbc, PlatformTransactionManager transactions) {
		if (!plan.importable()) throw new ImportException("plan is not importable: " + plan.errors());
		return new TransactionTemplate(transactions).execute(status -> write(plan, datasetVersionId, jdbc));
	}

	private static Result write(Plan plan, long datasetVersionId, JdbcTemplate jdbc) {
		if (jdbc.queryForList("SELECT dataset_version_id FROM dataset_version WHERE dataset_version_id=? FOR SHARE",
				datasetVersionId).size() != 1) {
			throw new ImportException("dataset_version " + datasetVersionId + " does not exist");
		}
		Map<String, Long> ids = new HashMap<>();
		int inserted = 0;
		int existing = 0;
		for (Entry entry : plan.entries()) {
			Long parentId = entry.parentStandardName() == null ? null : ids.computeIfAbsent(entry.parentStandardName(),
					parent -> {
						Map<String, Object> row = existing(jdbc, parent);
						if (row == null) throw new ImportException("parent " + parent + " does not exist");
						return ((Number) row.get("excipient_id")).longValue();
					});
			Map<String, Object> row = existing(jdbc, entry.standardName());
			if (row == null) {
				jdbc.update("INSERT INTO excipient (standard_name, name_tr, parent_excipient_id, dataset_version_id) VALUES (?, ?, ?, ?)",
						entry.standardName(), entry.nameTr(), parentId, datasetVersionId);
				row = existing(jdbc, entry.standardName());
				if (row == null) throw new ImportException("inserted entry " + entry.standardName() + " cannot be read back");
				inserted++;
			}
			else {
				Object storedParent = row.get("parent_excipient_id");
				Long storedParentId = storedParent == null ? null : ((Number) storedParent).longValue();
				if (!entry.nameTr().equals(row.get("name_tr")) || !Objects.equals(parentId, storedParentId)
						|| Boolean.TRUE.equals(row.get("retired")) || Integer.valueOf(1).equals(row.get("retired"))) {
					throw new ImportException("entry " + entry.standardName() + " already exists with other values or is retired");
				}
				existing++;
			}
			ids.put(entry.standardName(), ((Number) row.get("excipient_id")).longValue());
		}
		int sourcesInserted = 0;
		int sourcesExisting = 0;
		for (Source source : plan.sources()) {
			List<Map<String, Object>> documents = jdbc.queryForList(
					"SELECT source_id FROM source_document WHERE url=? AND document_type='SMPC_KUB'", source.kubUrl());
			if (documents.size() != 1) {
				throw new ImportException("expected one KÜB source_document for " + source.kubUrl() + ", found " + documents.size());
			}
			long sourceId = ((Number) documents.get(0).get("source_id")).longValue();
			long excipientId = ids.get(source.standardName());
			if (jdbc.queryForList("SELECT 1 FROM excipient_source WHERE excipient_id=? AND source_id=? AND source_text=?",
					excipientId, sourceId, source.sourceText()).isEmpty()) {
				jdbc.update("INSERT INTO excipient_source (excipient_id, source_id, source_text) VALUES (?, ?, ?)",
						excipientId, sourceId, source.sourceText());
				sourcesInserted++;
			}
			else {
				sourcesExisting++;
			}
		}
		return new Result(inserted, existing, sourcesInserted, sourcesExisting);
	}

	private static Map<String, Object> existing(JdbcTemplate jdbc, String standardName) {
		List<Map<String, Object>> rows = jdbc.queryForList(
				"SELECT excipient_id, name_tr, parent_excipient_id, retired FROM excipient WHERE standard_name=? FOR UPDATE",
				standardName);
		if (rows.size() > 1) throw new ImportException("standard_name " + standardName + " is not unique");
		return rows.isEmpty() ? null : rows.get(0);
	}

	/** Parents first. A parent outside the file must already exist; {@link #apply} checks it. */
	private static List<Entry> order(Map<String, Entry> entries, List<String> errors) {
		List<Entry> ordered = new ArrayList<>();
		Set<String> done = new HashSet<>();
		for (Entry entry : entries.values()) {
			List<Entry> chain = new ArrayList<>();
			Set<String> seen = new HashSet<>();
			Entry current = entry;
			while (current != null && !done.contains(current.standardName())) {
				if (!seen.add(current.standardName())) {
					errors.add("parent cycle through " + current.standardName());
					return List.of();
				}
				chain.add(0, current);
				current = current.parentStandardName() == null ? null : entries.get(current.parentStandardName());
			}
			for (Entry link : chain) {
				if (done.add(link.standardName())) ordered.add(link);
			}
		}
		return ordered;
	}

	private static String text(String raw, String field, String line, List<String> errors) {
		String value = Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
		int length = value.codePointCount(0, value.length());
		if (length == 0 || length > MAX_LENGTH || value.chars().anyMatch(Character::isISOControl)) {
			errors.add(line + field + " must be 1-" + MAX_LENGTH + " characters without control characters");
			return null;
		}
		return value;
	}

	private static String url(String raw, String line, List<String> errors) {
		String value = raw.strip();
		try {
			URI uri = new URI(value);
			if ("https".equals(uri.getScheme()) && uri.getHost() != null && value.length() <= 1024) return value;
		}
		catch (java.net.URISyntaxException invalid) {
			// reported below
		}
		errors.add(line + "kub_url must be an absolute https URL");
		return null;
	}

	/** RFC 4180: comma separated, double-quoted fields may hold commas, quotes ("") and line breaks. */
	static List<List<String>> parse(String csv) {
		List<List<String>> rows = new ArrayList<>();
		List<String> row = new ArrayList<>();
		StringBuilder field = new StringBuilder();
		boolean quoted = false;
		boolean any = false;
		for (int i = 0; i < csv.length(); i++) {
			char c = csv.charAt(i);
			if (quoted) {
				if (c == '"' && i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
					field.append('"');
					i++;
				}
				else if (c == '"') {
					quoted = false;
					if (i + 1 < csv.length() && ",\r\n".indexOf(csv.charAt(i + 1)) < 0) {
						throw new IllegalArgumentException("malformed CSV: text after a closing quote");
					}
				}
				else {
					field.append(c);
				}
				continue;
			}
			if (c == '"' && field.isEmpty()) {
				quoted = true;
				any = true;
			}
			else if (c == '"') {
				throw new IllegalArgumentException("malformed CSV: quote inside an unquoted field");
			}
			else if (c == ',') {
				row.add(field.toString());
				field.setLength(0);
				any = true;
			}
			else if (c == '\n' || c == '\r') {
				if (c == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') i++;
				if (any || !field.isEmpty()) {
					row.add(field.toString());
					rows.add(row);
				}
				row = new ArrayList<>();
				field.setLength(0);
				any = false;
			}
			else {
				field.append(c);
				any = true;
			}
		}
		if (quoted) throw new IllegalArgumentException("malformed CSV: unterminated quote");
		if (any || !field.isEmpty()) {
			row.add(field.toString());
			rows.add(row);
		}
		return rows;
	}
}
