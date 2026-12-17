package com.pharmassist.excipientimport;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.pharmassist.backend.medication.ExcipientImport;

/**
 * Explicit operator entry point.
 * Does not start Spring Boot, run migrations or start an HTTP server.
 */
public final class ExcipientImportApplication {

    private static final long MAX_CSV_BYTES = 5L * 1024 * 1024;

    private ExcipientImportApplication() {
    }

    public static void main(String[] args) {
        int result = run(args, System.out, System.err);

        if (result != 0) {
            System.exit(result);
        }
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 1 && "--help".equals(args[0])) {
            usage(out);
            return 0;
        }

        boolean apply = args.length == 11
                && "--apply".equals(args[2])
                && "--port".equals(args[3])
                && "--database".equals(args[5])
                && "--dataset-id".equals(args[7])
                && "--confirm".equals(args[9]);

        if (!apply && args.length != 2 && args.length != 3) {
            usage(err);
            return 2;
        }

        if (!"--csv".equals(args[0])
                || (!apply && args.length == 3 && !"--dry-run".equals(args[2]))) {
            usage(err);
            return 2;
        }

        try {
            Path csv = Path.of(args[1]);

            if (!Files.isRegularFile(csv)
                    || !Files.isReadable(csv)) {
                err.println("ERROR: CSV must be a readable regular file.");
                return 2;
            }

            if (Files.size(csv) > MAX_CSV_BYTES) {
                err.println("ERROR: CSV exceeds the permitted size.");
                return 2;
            }

            byte[] bytes;
            try (var input = Files.newInputStream(csv)) {
                bytes = input.readNBytes((int) MAX_CSV_BYTES + 1);
            }

            if (bytes.length > MAX_CSV_BYTES) {
                err.println("ERROR: CSV exceeds the permitted size.");
                return 2;
            }

            String content = StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();

            String sha256 = sha256(bytes);
            var plan = ExcipientImport.plan(content);

            out.println("Mode: " + (apply ? "APPLY" : "DRY_RUN"));
            out.println("CSV SHA-256: " + sha256);
            out.println("Entries: " + plan.entries().size());
            out.println("Source references: " + plan.sources().size());
            out.println("Rejected rows: " + plan.rejectedRows());
            out.println("Validation errors: " + plan.errors().size());
            if (!apply || !plan.importable()) {
                out.println("Database accessed: false");
            }

            if (!plan.importable()) {
                for (String error : plan.errors()) {
                    err.println("ERROR: " + error);
                }

                err.println("EXCIPIENT_IMPORT_REFUSED");
                return 3;
            }

            if (apply) {
                return LocalExcipientImport.apply(
                        plan, sha256, args[4], args[6],
                        args[8], args[10], out, err);
            }

            out.println("EXCIPIENT_DRY_RUN_SUCCESS");
            return 0;
        }
        catch (IOException | IllegalArgumentException failure) {
            err.println("ERROR: Unable to read or validate the CSV.");
            return 2;
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes));
        }
        catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static void usage(PrintStream out) {
        out.println("Usage: --csv <file> [--dry-run]");
        out.println("Dry-run is the default mode.");
        out.println("No database connection or writes are performed in dry-run.");
        out.println("Local test apply:");
        out.println("--csv <file> --apply --port <port> --database <schema>"
                + " --dataset-id <id> --confirm <target-and-sha256>");
        out.println("Only dedicated disposable loopback test schemas are supported.");
    }
}
