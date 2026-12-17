package com.pharmassist.backend.medication;

import static org.assertj.core.api.Assertions.*;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.pharmassist.backend.testsupport.IsolatedDatabaseTest;
import com.pharmassist.backend.medication.ExcipientImport.Result;
import com.pharmassist.backend.medication.ExcipientImport.ImportException;

/**
 * Real MySQL verification using synthetic data only.
 * No enclosing test transaction: the importer owns its transaction.
 */
@IsolatedDatabaseTest
class ExcipientImportIntegrationTest {

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;

    private String prefix;
    private String url;
    private long dataset1;
    private long dataset2;
    private long sourceId;

    @BeforeEach
    void setup() {
        assertThat(TransactionSynchronizationManager
                .isActualTransactionActive()).isFalse();

        prefix = "ex-" + UUID.randomUUID().toString().substring(0, 12);
        url = "https://example.invalid/" + prefix + "/synthetic.pdf";

        dataset1 = dataset(prefix + "-1");
        dataset2 = dataset(prefix + "-2");

        jdbc.update("""
                INSERT INTO source_document
                (document_type,title,url,document_version_date,
                 access_date,last_review_date,file_sha256)
                VALUES ('SMPC_KUB','Synthetic test document',?,
                        '2026-01-01','2026-01-02','2026-01-03',?)
                """, url, "0".repeat(64));

        sourceId = jdbc.queryForObject(
                "SELECT source_id FROM source_document WHERE url=?",
                Long.class, url);
    }

    @AfterEach
    void cleanup() {
        if (prefix == null) return;

        jdbc.update("""
                DELETE es FROM excipient_source es
                JOIN excipient e ON e.excipient_id=es.excipient_id
                WHERE e.standard_name LIKE ?
                """, prefix + "-%");

        jdbc.update("""
                DELETE FROM excipient
                WHERE standard_name LIKE ?
                AND parent_excipient_id IS NOT NULL
                """, prefix + "-%");

        jdbc.update(
                "DELETE FROM excipient WHERE standard_name LIKE ?",
                prefix + "-%");

        jdbc.update("DELETE FROM source_document WHERE url=?", url);

        jdbc.update(
                "DELETE FROM dataset_version WHERE version_label IN (?,?)",
                prefix + "-1", prefix + "-2");
    }

    private long dataset(String label) {
        jdbc.update(
                "INSERT INTO dataset_version(version_label) VALUES (?)",
                label);

        return jdbc.queryForObject(
                "SELECT dataset_version_id FROM dataset_version WHERE version_label=?",
                Long.class, label);
    }

    private String name(String suffix) {
        return prefix + "-" + suffix;
    }

    private String row(String suffix, String parent, String text,
                       String sourceUrl, String decision) {
        return String.join(",",
                name(suffix),
                "Synthetic " + name(suffix),
                parent == null ? "" : name(parent),
                text,
                sourceUrl,
                decision);
    }

    private ExcipientImport.Plan plan(String... rows) {
        return ExcipientImport.plan(
                String.join(",", ExcipientImport.HEADER)
                + "\n" + String.join("\n", rows) + "\n");
    }

    private Result apply(ExcipientImport.Plan plan, long dataset) {
        return ExcipientImport.apply(plan, dataset, jdbc, manager);
    }

    private long id(String suffix) {
        return jdbc.queryForObject(
                "SELECT excipient_id FROM excipient WHERE standard_name=?",
                Long.class, name(suffix));
    }

    private long entryCount() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM excipient WHERE standard_name LIKE ?",
                Long.class, prefix + "-%");
    }

    private long sourceCount() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM excipient_source WHERE source_id=?",
                Long.class, sourceId);
    }

    @Test
    void importsReviewedEntriesWithParentAndSourceReferences() {
        var plan = plan(
                row("child", "parent", "Synthetic child", url, "APPROVED"),
                row("parent", null, "Synthetic parent", url, "APPROVED"));

        assertThat(plan.importable()).isTrue();

        assertThat(apply(plan, dataset1))
                .isEqualTo(new Result(2, 0, 2, 0));

        long parent = id("parent");
        long child = id("child");

        assertThat(parent).isNotEqualTo(child);
        assertThat(entryCount()).isEqualTo(2);
        assertThat(sourceCount()).isEqualTo(2);

        assertThat(jdbc.queryForObject(
                "SELECT parent_excipient_id FROM excipient WHERE excipient_id=?",
                Long.class, child)).isEqualTo(parent);

        assertThat(jdbc.queryForObject("""
                SELECT source_text FROM excipient_source
                WHERE excipient_id=? AND source_id=?
                """, String.class, child, sourceId))
                .isEqualTo("Synthetic child");

        var dictionary = new ExcipientDictionary(jdbc);

        assertThat(dictionary.options())
                .extracting(ExcipientCatalog.Option::excipientId)
                .contains(parent, child);
    }

    @Test
    void repeatedImportsAndNewDatasetVersionsPreserveIds() {
        var original = plan(
                row("first", null, "Synthetic first", url, "APPROVED"));

        assertThat(apply(original, dataset1))
                .isEqualTo(new Result(1, 0, 1, 0));

        long originalId = id("first");

        assertThat(apply(original, dataset1))
                .isEqualTo(new Result(0, 1, 0, 1));

        var next = plan(
                row("first", null, "Synthetic first", url, "APPROVED"),
                row("second", null, "Synthetic second", url, "APPROVED"));

        assertThat(apply(next, dataset2))
                .isEqualTo(new Result(1, 1, 1, 1));

        assertThat(id("first")).isEqualTo(originalId);
        assertThat(id("second")).isNotEqualTo(originalId);

        assertThat(jdbc.queryForObject(
                "SELECT dataset_version_id FROM excipient WHERE excipient_id=?",
                Long.class, originalId)).isEqualTo(dataset1);

        assertThat(jdbc.queryForObject(
                "SELECT dataset_version_id FROM excipient WHERE excipient_id=?",
                Long.class, id("second"))).isEqualTo(dataset2);

        assertThat(entryCount()).isEqualTo(2);
        assertThat(sourceCount()).isEqualTo(2);
    }

    @Test
    void missingSourceRollsBackEntriesAndEarlierSourceWrites() {
        var plan = plan(
                row("first", null, "Synthetic first", url, "APPROVED"),
                row("second", null, "Synthetic second",
                        url + "/missing", "APPROVED"));

        assertThat(plan.importable()).isTrue();

        assertThatThrownBy(() -> apply(plan, dataset1))
                .isInstanceOf(ImportException.class)
                .hasMessageContaining("source_document");

        assertThat(entryCount()).isZero();
        assertThat(sourceCount()).isZero();
    }

    @Test
    void conflictingExistingEntryRollsBackEarlierNewEntry() {
        var original = plan(
                row("existing", null, "Synthetic original", url, "APPROVED"));

        apply(original, dataset1);

        long originalId = id("existing");

        String conflicting = String.join(",",
                name("existing"), "Different synthetic name", "",
                "Conflicting source", url, "APPROVED");

        var plan = plan(
                row("new", null, "Synthetic new", url, "APPROVED"),
                conflicting);

        assertThatThrownBy(() -> apply(plan, dataset2))
                .isInstanceOf(ImportException.class)
                .hasMessageContaining("other values");

        assertThat(entryCount()).isEqualTo(1);
        assertThat(sourceCount()).isEqualTo(1);
        assertThat(id("existing")).isEqualTo(originalId);

        assertThat(jdbc.queryForObject(
                "SELECT name_tr FROM excipient WHERE excipient_id=?",
                String.class, originalId))
                .isEqualTo("Synthetic " + name("existing"));
    }

    @Test
    void retiredEntriesCannotBeReimportedOrSelected() {
        var plan = plan(
                row("retired", null, "Synthetic retired", url, "APPROVED"));

        apply(plan, dataset1);

        long originalId = id("retired");

        jdbc.update(
                "UPDATE excipient SET retired=TRUE WHERE excipient_id=?",
                originalId);

        assertThatThrownBy(() -> apply(plan, dataset2))
                .isInstanceOf(ImportException.class)
                .hasMessageContaining("retired");

        assertThat(id("retired")).isEqualTo(originalId);
        assertThat(entryCount()).isEqualTo(1);
        assertThat(sourceCount()).isEqualTo(1);

        var dictionary = new ExcipientDictionary(jdbc);

        assertThat(dictionary.isSelectable(originalId)).isFalse();

        assertThat(dictionary.options())
                .extracting(ExcipientCatalog.Option::excipientId)
                .doesNotContain(originalId);
    }

    @Test
    void pendingReviewPreventsAllDatabaseWrites() {
        var plan = plan(
                row("approved", null, "Synthetic approved", url, "APPROVED"),
                row("pending", null, "Synthetic pending", url, "PENDING_REVIEW"));

        assertThat(plan.importable()).isFalse();

        assertThatThrownBy(() -> apply(plan, dataset1))
                .isInstanceOf(ImportException.class)
                .hasMessageContaining("not importable");

        assertThat(entryCount()).isZero();
        assertThat(sourceCount()).isZero();
    }
}
