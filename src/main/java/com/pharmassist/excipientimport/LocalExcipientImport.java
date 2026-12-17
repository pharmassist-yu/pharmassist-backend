package com.pharmassist.excipientimport;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Properties;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.pharmassist.backend.medication.ExcipientImport;

/**
 * Local synthetic verification only.
 * No production or staging database support.
 */
final class LocalExcipientImport {

    private LocalExcipientImport() {
    }

    static int apply(
            ExcipientImport.Plan plan,
            String sha256,
            String portValue,
            String database,
            String datasetValue,
            String confirmation,
            PrintStream out,
            PrintStream err) {

        if (!plan.importable()) {
            err.println("ERROR: Import plan is not valid.");
            return 3;
        }

        final int port;
        final long datasetId;

        try {
            port = Integer.parseInt(portValue);
            datasetId = Long.parseLong(datasetValue);
        }
        catch (NumberFormatException invalid) {
            err.println("ERROR: Invalid port or dataset ID.");
            return 2;
        }

        if (port < 1 || port > 65535 || datasetId <= 0
                || !database.matches(
                        "pharmassist_excipient_test_[a-z0-9]{8,24}")
                || !sha256.matches("[a-f0-9]{64}")) {

            err.println("ERROR: Invalid or non-test database target.");
            return 2;
        }

        String target = database + "@127.0.0.1:" + port;

        String expected = target + ":" + datasetId + ":" + sha256;

        if (!expected.equals(confirmation)) {
            err.println("ERROR: Explicit target, dataset and CSV confirmation required.");
            return 2;
        }

        String username = System.getenv("EXCIPIENT_TEST_DB_USERNAME");
        String password = System.getenv("EXCIPIENT_TEST_DB_PASSWORD");

        if (username == null
                || !username.matches("excipient_test_[a-z0-9]{8,16}")
                || password == null
                || password.isBlank()) {

            err.println("ERROR: Dedicated test credentials required.");
            return 2;
        }

        String truststorePath =
                System.getenv("EXCIPIENT_TEST_TRUSTSTORE_PATH");

        String truststorePassword =
                System.getenv("EXCIPIENT_TEST_TRUSTSTORE_PASSWORD");

        if (truststorePath == null || truststorePath.isBlank()
                || truststorePassword == null
                || truststorePassword.isBlank()) {

            err.println("ERROR: Dedicated test TLS truststore required.");
            return 2;
        }

        final Path truststore;

        try {
            truststore = Path.of(truststorePath).toRealPath();

            if (!Files.isRegularFile(truststore)
                    || !Files.isReadable(truststore)) {

                err.println("ERROR: Invalid test TLS truststore.");
                return 2;
            }

            char[] secret = truststorePassword.toCharArray();

            try (var input = Files.newInputStream(truststore)) {
                KeyStore store = KeyStore.getInstance("PKCS12");
                store.load(input, secret);

                if (store.size() == 0) {
                    err.println("ERROR: Empty test TLS truststore.");
                    return 2;
                }
            }
            finally {
                Arrays.fill(secret, (char) 0);
            }
        }
        catch (Exception failure) {
            err.println("ERROR: Unable to validate test TLS truststore.");
            return 2;
        }

        String jdbcUrl = "jdbc:mysql://127.0.0.1:" + port
                + "/" + database
                + "?sslMode=VERIFY_IDENTITY"
                + "&tlsVersions=TLSv1.2,TLSv1.3"
                + "&connectTimeout=5000"
                + "&socketTimeout=15000"
                + "&allowPublicKeyRetrieval=false";

        try {
            var dataSource = new DriverManagerDataSource();
            dataSource.setDriverClassName("com.mysql.cj.jdbc.Driver");
            dataSource.setUrl(jdbcUrl);
            dataSource.setUsername(username);
            dataSource.setPassword(password);

            var tls = new Properties();

            tls.setProperty(
                    "trustCertificateKeyStoreUrl",
                    truststore.toUri().toASCIIString());

            tls.setProperty(
                    "trustCertificateKeyStoreType", "PKCS12");

            tls.setProperty(
                    "trustCertificateKeyStorePassword",
                    truststorePassword);

            tls.setProperty(
                    "fallbackToSystemTrustStore", "false");

            dataSource.setConnectionProperties(tls);


            var jdbc = new JdbcTemplate(dataSource);
            var manager = new DataSourceTransactionManager(dataSource);

            out.println("Database connection attempted: true");

            String connectedDatabase =
                    jdbc.queryForObject("SELECT DATABASE()", String.class);

            if (!database.equals(connectedDatabase)) {
                err.println("ERROR: Connected database does not match confirmed target.");
                return 4;
            }

            String version =
                    jdbc.queryForObject("SELECT VERSION()", String.class);

            if (version == null || !version.startsWith("8.4.")) {
                err.println("ERROR: MySQL 8.4 test fixture required.");
                return 4;
            }

            Long migration = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM flyway_schema_history
                    WHERE version='8' AND success=1
                    """, Long.class);

            if (migration == null || migration != 1L) {
                err.println("ERROR: V8 migration is not ready.");
                return 4;
            }

            var result = ExcipientImport.apply(
                    plan, datasetId, jdbc, manager);

            out.println("Inserted entries: " + result.insertedEntries());
            out.println("Existing entries: " + result.existingEntries());
            out.println("Inserted sources: " + result.insertedSources());
            out.println("Existing sources: " + result.existingSources());

            out.println("EXCIPIENT_LOCAL_APPLY_SUCCESS");
            return 0;
        }
        catch (RuntimeException failure) {
            err.println("ERROR: Local import failed. No success recorded.");
            err.println("Failure type: " + failure.getClass().getSimpleName());
            return 4;
        }
    }
}
