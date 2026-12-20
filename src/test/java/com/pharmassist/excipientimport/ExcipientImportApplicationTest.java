package com.pharmassist.excipientimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.pharmassist.backend.medication.ExcipientImport;

class ExcipientImportApplicationTest {

    @TempDir
    Path directory;

    private static final String HEADER =
            String.join(",", ExcipientImport.HEADER) + "\n";

    private static final String APPROVED =
            "synthetic-a,Synthetic A,,Synthetic source,"
            + "https://example.invalid/a.pdf,APPROVED\n";

    private static final String PENDING =
            "synthetic-b,Synthetic B,,Synthetic source,"
            + "https://example.invalid/b.pdf,PENDING_REVIEW\n";

    private record Execution(int code, String output, String error) {}

    private Path csv(String content) throws IOException {
        return Files.writeString(
                directory.resolve("synthetic.csv"),
                content, StandardCharsets.UTF_8);
    }

    private Execution execute(String... args) {
        var stdout = new ByteArrayOutputStream();
        var stderr = new ByteArrayOutputStream();

        int code;

        try (var out = new PrintStream(
                     stdout, true, StandardCharsets.UTF_8);
             var err = new PrintStream(
                     stderr, true, StandardCharsets.UTF_8)) {

            code = ExcipientImportApplication.run(args, out, err);
        }

        return new Execution(
                code,
                stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    @Test
    void validCsvDefaultsToDryRun() throws IOException {
        var result = execute(
                "--csv", csv(HEADER + APPROVED).toString());

        assertThat(result.code()).isZero();
        assertThat(result.output()).contains(
                "Mode: DRY_RUN",
                "Entries: 1",
                "Source references: 1",
                "Validation errors: 0",
                "Database accessed: false",
                "EXCIPIENT_DRY_RUN_SUCCESS");

        assertThat(result.error()).isEmpty();
    }

    @Test
    void explicitDryRunIsSupported() throws IOException {
        var result = execute(
                "--csv",
                csv(HEADER + APPROVED).toString(),
                "--dry-run");

        assertThat(result.code()).isZero();
        assertThat(result.output()).contains(
                "Database accessed: false",
                "EXCIPIENT_DRY_RUN_SUCCESS");
    }

    @Test
    void pendingReviewRefusesEntireCsv() throws IOException {
        var result = execute(
                "--csv",
                csv(HEADER + APPROVED + PENDING).toString());

        assertThat(result.code()).isEqualTo(3);
        assertThat(result.output()).contains(
                "Entries: 0",
                "Database accessed: false");

        assertThat(result.error()).contains(
                "review is not complete",
                "EXCIPIENT_IMPORT_REFUSED");
    }

    @Test
    void invalidHeaderIsRejected() throws IOException {
        var result = execute(
                "--csv", csv("invalid,header\n").toString());

        assertThat(result.code()).isEqualTo(3);
        assertThat(result.error()).contains(
                "header must be",
                "EXCIPIENT_IMPORT_REFUSED");
    }

    @Test
    void missingFileIsRejected() {
        var result = execute(
                "--csv",
                directory.resolve("missing.csv").toString());

        assertThat(result.code()).isEqualTo(2);
        assertThat(result.error()).contains(
                "readable regular file");
    }

    @Test
    void oversizedFileIsRejected() throws IOException {
        Path file = directory.resolve("oversized.csv");

        Files.write(file, new byte[5 * 1024 * 1024 + 1]);

        var result = execute("--csv", file.toString());

        assertThat(result.code()).isEqualTo(2);
        assertThat(result.error()).contains(
                "exceeds the permitted size");
    }

    @Test
    void incompleteApplyRequestIsRejected() throws IOException {
        var result = execute(
                "--csv",
                csv(HEADER + APPROVED).toString(),
                "--apply");

        assertThat(result.code()).isEqualTo(2);
        assertThat(result.error()).contains("Usage:");
        assertThat(result.output()).doesNotContain(
                "EXCIPIENT_DRY_RUN_SUCCESS");
    }

    @Test
    void helpDoesNotRequireFileOrDatabase() {
        var result = execute("--help");

        assertThat(result.code()).isZero();
        assertThat(result.output()).contains(
                "Usage:",
                "Dry-run is the default mode.",
                "No database connection or writes");

        assertThat(result.error()).isEmpty();
    }

    private Execution applyRequest(
            Path file, String port, String database,
            String dataset, String confirmation) {

        return execute(
                "--csv", file.toString(),
                "--apply",
                "--port", port,
                "--database", database,
                "--dataset-id", dataset,
                "--confirm", confirmation);
    }

    private void assertNoConnection(Execution result, int code) {
        assertThat(result.code()).isEqualTo(code);

        assertThat(result.output()).doesNotContain(
                "Database connection attempted: true",
                "EXCIPIENT_LOCAL_APPLY_SUCCESS");
    }

    @Test
    void rejectsStagingDatabaseTarget() throws IOException {
        var result = applyRequest(
                csv(HEADER + APPROVED),
                "3306", "pharmassist_staging", "1", "invalid");

        assertNoConnection(result, 2);
        assertThat(result.error()).contains("non-test database target");
    }

    @Test
    void rejectsJdbcParameterInjection() throws IOException {
        var result = applyRequest(
                csv(HEADER + APPROVED),
                "3306",
                "pharmassist_excipient_test_abcdefgh?sslMode=DISABLED",
                "1", "invalid");

        assertNoConnection(result, 2);
        assertThat(result.error()).contains("non-test database target");
    }

    @Test
    void rejectsInvalidPorts() throws IOException {
        Path file = csv(HEADER + APPROVED);

        for (String port : new String[] {
                "0", "-1", "65536", "invalid", "3306/other"}) {

            assertNoConnection(applyRequest(
                    file, port,
                    "pharmassist_excipient_test_abcdefgh",
                    "1", "invalid"), 2);
        }
    }

    @Test
    void rejectsInvalidDatasetIds() throws IOException {
        Path file = csv(HEADER + APPROVED);

        for (String id : new String[] {
                "0", "-1", "invalid", "9223372036854775808"}) {

            assertNoConnection(applyRequest(
                    file, "3306",
                    "pharmassist_excipient_test_abcdefgh",
                    id, "invalid"), 2);
        }
    }

    @Test
    void rejectsIncorrectTargetConfirmation() throws IOException {
        var result = applyRequest(
                csv(HEADER + APPROVED),
                "3306",
                "pharmassist_excipient_test_abcdefgh",
                "1", "incorrect-confirmation");

        assertNoConnection(result, 2);

        assertThat(result.error()).contains(
                "Explicit target, dataset and CSV confirmation required");
    }

    @Test
    void rejectsChangedCsvAfterDryRun() throws Exception {
        Path file = csv(HEADER + APPROVED);

        byte[] originalBytes = Files.readAllBytes(file);

        String originalHash = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest(originalBytes));

        String confirmation =
                "pharmassist_excipient_test_abcdefgh@127.0.0.1:3306:1:"
                + originalHash;

        Files.writeString(file,
                HEADER + APPROVED.replace("Synthetic A", "Changed name"),
                StandardCharsets.UTF_8);

        var result = applyRequest(
                file, "3306",
                "pharmassist_excipient_test_abcdefgh",
                "1", confirmation);

        assertNoConnection(result, 2);

        assertThat(result.error()).contains(
                "Explicit target, dataset and CSV confirmation required");
    }

    @Test
    void rejectsPendingReviewBeforeAnyDatabaseConnection()
            throws IOException {

        var result = applyRequest(
                csv(HEADER + APPROVED + PENDING),
                "3306",
                "pharmassist_excipient_test_abcdefgh",
                "1", "invalid");

        assertNoConnection(result, 3);

        assertThat(result.error()).contains(
                "review is not complete",
                "EXCIPIENT_IMPORT_REFUSED");
    }

    @Test
    void rejectsMalformedUtf8() throws IOException {
        Path file = directory.resolve("invalid-utf8.csv");

        Files.write(file, new byte[] {
                (byte) 0xC3, (byte) 0x28
        });

        var result = execute("--csv", file.toString());

        assertNoConnection(result, 2);

        assertThat(result.error()).contains(
                "Unable to read or validate the CSV");
    }

}
