package com.pharmassist.backend.medication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import com.pharmassist.backend.medication.ExcipientImport.Entry;
import com.pharmassist.backend.medication.ExcipientImport.ImportException;

/** Synthetic data only. The database is an in-memory stand-in for the V8 tables; nothing connects anywhere. */
class ExcipientImportTest {
	private static final String HEADER = String.join(",", ExcipientImport.HEADER) + "\r\n";
	private static final String URL_A = "https://kub.example.test/a.pdf";
	private static final String URL_B = "https://kub.example.test/b.pdf";

	private static String csv(String... rows) {
		return HEADER + String.join("\r\n", rows) + "\r\n";
	}

	@Test
	void approvedRowsBecomeAPlanWithParentsFirstAndRejectedRowsAreSkipped() {
		var plan = ExcipientImport.plan("﻿" + csv(
				"Sentetik Alt,Sentetik alt,Sentetik Üst,\"Alt, 1\",https://kub.example.test/a.pdf,APPROVED",
				"Sentetik Üst,Sentetik üst,,Üst 1,https://kub.example.test/a.pdf,APPROVED",
				"Sentetik Üst,Sentetik üst,,Üst 2,https://kub.example.test/b.pdf,APPROVED",
				"Reddedilen,Reddedilen,,Ret,https://kub.example.test/a.pdf,REJECTED"));
		assertThat(plan.errors()).isEmpty();
		assertThat(plan.importable()).isTrue();
		assertThat(plan.rejectedRows()).isEqualTo(1);
		assertThat(plan.entries()).extracting(Entry::standardName).containsExactly("Sentetik Üst", "Sentetik Alt");
		assertThat(plan.sources()).hasSize(3).anySatisfy(source -> assertThat(source.sourceText()).isEqualTo("Alt, 1"));
	}

	@Test
	void textIsTrimmedAndNfcNormalised() {
		var plan = ExcipientImport.plan(csv("  Sentetik Ü  ,Sentetik ü,, Kaynak ,https://kub.example.test/a.pdf,APPROVED"));
		assertThat(plan.entries()).containsExactly(new Entry("Sentetik Ü", "Sentetik ü", null));
		assertThat(plan.sources().get(0).sourceText()).isEqualTo("Kaynak");
	}

	@Test
	void incompleteReviewRefusesTheWholeFile() {
		var plan = ExcipientImport.plan(csv(
				"Sentetik A,Sentetik a,,A,https://kub.example.test/a.pdf,APPROVED",
				"Sentetik B,Sentetik b,,B,https://kub.example.test/a.pdf,PENDING_REVIEW"));
		assertThat(plan.importable()).isFalse();
		assertThat(plan.entries()).isEmpty();
		assertThat(plan.errors()).containsExactly("row 3: review is not complete");
	}

	@Test
	void invalidAndAmbiguousRowsAreReportedAndNothingIsPlanned() {
		String longText = "x".repeat(ExcipientImport.MAX_LENGTH + 1);
		var plan = ExcipientImport.plan(csv(
				"Sentetik A,Sentetik a,,A,https://kub.example.test/a.pdf,approved",
				",Boş,,A,https://kub.example.test/a.pdf,APPROVED",
				"Sentetik C,Sentetik c,,A,http://kub.example.test/a.pdf,APPROVED",
				"Sentetik D,Sentetik d,," + longText + ",https://kub.example.test/a.pdf,APPROVED",
				"Sentetik E,Sentetik e,Sentetik E,E,https://kub.example.test/a.pdf,APPROVED",
				"Sentetik F,Sentetik f,,F1,https://kub.example.test/a.pdf,APPROVED",
				"Sentetik F,Başka ad,,F2,https://kub.example.test/a.pdf,APPROVED",
				"sentetik f,Sentetik f küçük,,F3,https://kub.example.test/a.pdf,APPROVED",
				"Sentetik G,SENTETİK F,,G,https://kub.example.test/a.pdf,APPROVED",
				"Sentetik H,Sentetik h,,F1,https://kub.example.test/a.pdf,APPROVED",
				"Sentetik F,Sentetik f,,F1,https://kub.example.test/a.pdf,APPROVED",
				"Sentetik I,Sentetik i,,I\u0007,https://kub.example.test/a.pdf,APPROVED",
				"eksik,sütun"));
		assertThat(plan.importable()).isFalse();
		assertThat(plan.entries()).isEmpty();
		assertThat(plan.sources()).isEmpty();
		assertThat(plan.errors()).containsExactly(
				"row 2: reviewer_decision must be APPROVED, REJECTED or PENDING_REVIEW",
				"row 3: standard_name must be 1-255 characters without control characters",
				"row 4: kub_url must be an absolute https URL",
				"row 5: source_text must be 1-255 characters without control characters",
				"row 6: an entry cannot be its own parent",
				"row 8: standard_name has a different name_tr or parent in another row",
				"row 9: differs from another entry only by letter case; resolve the ambiguity in review",
				"row 10: differs from another entry only by letter case; resolve the ambiguity in review",
				"row 11: the same source text is mapped to two entries",
				"row 12: duplicate source row",
				"row 13: source_text must be 1-255 characters without control characters",
				"row 14: expected 6 columns");
	}

	@Test
	void malformedFilesCyclesAndEmptyFilesAreRefused() {
		assertThat(ExcipientImport.plan("a,b\n").errors()).containsExactly("header must be " + String.join(",", ExcipientImport.HEADER));
		assertThat(ExcipientImport.plan(HEADER + "\"open,x").errors()).containsExactly("malformed CSV: unterminated quote");
		assertThat(ExcipientImport.plan(HEADER + "a\"b,x").errors()).containsExactly("malformed CSV: quote inside an unquoted field");
		assertThat(ExcipientImport.plan(HEADER).errors()).containsExactly("no APPROVED rows");
		assertThat(ExcipientImport.plan(csv("Sentetik R,Sentetik r,,R,https://kub.example.test/a.pdf,REJECTED")).importable()).isFalse();
		assertThat(ExcipientImport.plan(csv(
				"Sentetik A,Sentetik a,Sentetik B,A,https://kub.example.test/a.pdf,APPROVED",
				"Sentetik B,Sentetik b,Sentetik A,B,https://kub.example.test/a.pdf,APPROVED")).errors())
				.containsExactly("parent cycle through Sentetik A");
	}

	@Test
	void applyWritesEntriesAndSourcesOnceAndRerunsChangeNothing() {
		var db = new FakeTables();
		var plan = ExcipientImport.plan(csv(
				"Sentetik Alt,Sentetik alt,Sentetik Üst,Alt,https://kub.example.test/a.pdf,APPROVED",
				"Sentetik Üst,Sentetik üst,,Üst,https://kub.example.test/b.pdf,APPROVED"));
		assertThat(ExcipientImport.apply(plan, 1, db, db.transactions))
				.isEqualTo(new ExcipientImport.Result(2, 0, 2, 0));
		assertThat(db.excipients).hasSize(2);
		assertThat(db.excipients.get(1)).containsEntry("parent_excipient_id", db.excipients.get(0).get("excipient_id"))
				.containsEntry("dataset_version_id", 1L);
		assertThat(db.sources).containsExactlyInAnyOrder(List.of(2L, 10L, "Alt"), List.of(1L, 11L, "Üst"));
		assertThat(ExcipientImport.apply(plan, 1, db, db.transactions)).isEqualTo(new ExcipientImport.Result(0, 2, 0, 2));
		assertThat(db.excipients).hasSize(2);
		assertThat(db.sources).hasSize(2);
		verify(db.transactions, times(2)).commit(any());
		verify(db.transactions, never()).rollback(any());
	}

	@Test
	void conflictsAndMissingReferencesRollBackTheWholePlan() {
		var db = new FakeTables();
		var plan = ExcipientImport.plan(csv("Sentetik A,Sentetik a,,A,https://kub.example.test/a.pdf,APPROVED"));
		assertThatThrownBy(() -> ExcipientImport.apply(plan, 99, db, db.transactions)).isInstanceOf(ImportException.class)
				.hasMessageContaining("dataset_version 99");
		db.excipient("Sentetik A", "Farklı ad", null, false);
		assertThatThrownBy(() -> ExcipientImport.apply(plan, 1, db, db.transactions)).hasMessageContaining("other values");
		db.excipients.clear();
		db.excipient("Sentetik A", "Sentetik a", null, true);
		assertThatThrownBy(() -> ExcipientImport.apply(plan, 1, db, db.transactions)).hasMessageContaining("retired");
		db.excipients.clear();
		var unknownSource = ExcipientImport.plan(csv("Sentetik A,Sentetik a,,A,https://kub.example.test/none.pdf,APPROVED"));
		assertThatThrownBy(() -> ExcipientImport.apply(unknownSource, 1, db, db.transactions))
				.hasMessageContaining("expected one KÜB source_document");
		var missingParent = ExcipientImport.plan(csv("Sentetik A,Sentetik a,Dışarıda,A,https://kub.example.test/a.pdf,APPROVED"));
		assertThatThrownBy(() -> ExcipientImport.apply(missingParent, 1, db, db.transactions))
				.hasMessageContaining("parent Dışarıda does not exist");
		verify(db.transactions, times(5)).rollback(any());
		verify(db.transactions, never()).commit(any());
	}

	@Test
	void applyRefusesAPlanWithErrorsWithoutTouchingTheDatabase() {
		var db = new FakeTables();
		var plan = ExcipientImport.plan(csv("Sentetik A,Sentetik a,,A,https://kub.example.test/a.pdf,PENDING_REVIEW"));
		assertThatThrownBy(() -> ExcipientImport.apply(plan, 1, db, db.transactions)).hasMessageContaining("not importable");
		verifyNoInteractions(db.transactions);
		assertThat(db.calls).isZero();
	}

	/** Answers exactly the statements ExcipientImport issues; an unknown statement fails the test. */
	private static final class FakeTables extends JdbcTemplate {
		final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
		final List<Map<String, Object>> excipients = new ArrayList<>();
		final List<List<Object>> sources = new ArrayList<>();
		final Map<String, Long> documents = Map.of(URL_A, 10L, URL_B, 11L);
		int calls;

		FakeTables() {
			when(transactions.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
		}

		void excipient(String standard, String name, Long parent, boolean retired) {
			Map<String, Object> row = new HashMap<>();
			row.put("excipient_id", (long) excipients.size() + 1);
			row.put("standard_name", standard);
			row.put("name_tr", name);
			row.put("parent_excipient_id", parent);
			row.put("retired", retired);
			excipients.add(row);
		}

		@Override
		public List<Map<String, Object>> queryForList(String sql, Object... args) {
			calls++;
			if (sql.startsWith("SELECT dataset_version_id FROM dataset_version")) {
				return args[0].equals(1L) ? List.of(Map.of("dataset_version_id", 1L)) : List.of();
			}
			if (sql.startsWith("SELECT excipient_id, name_tr, parent_excipient_id, retired FROM excipient")) {
				return excipients.stream().filter(row -> row.get("standard_name").equals(args[0])).toList();
			}
			if (sql.startsWith("SELECT source_id FROM source_document")) {
				Long id = documents.get(args[0]);
				return id == null ? List.of() : List.of(Map.of("source_id", id));
			}
			if (sql.startsWith("SELECT 1 FROM excipient_source")) {
				return sources.contains(List.of(args)) ? List.of(Map.of("1", 1)) : List.of();
			}
			throw new AssertionError("unexpected query " + sql);
		}

		@Override
		public int update(String sql, Object... args) {
			calls++;
			if (sql.startsWith("INSERT INTO excipient (")) {
				excipient((String) args[0], (String) args[1], (Long) args[2], false);
				excipients.get(excipients.size() - 1).put("dataset_version_id", args[3]);
				return 1;
			}
			if (sql.startsWith("INSERT INTO excipient_source")) {
				sources.add(List.of(args));
				return 1;
			}
			throw new AssertionError("unexpected update " + sql);
		}
	}
}
