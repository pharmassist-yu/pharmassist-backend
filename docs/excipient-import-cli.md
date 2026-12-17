# Controlled Excipient Import CLI

## Scope

SCRUM-133 / FR-1.4 local engineering support.

Standalone operator CLI reusing the existing ExcipientImport
validation and transactional persistence implementation.

No automatic startup import, HTTP endpoint or migration execution.
Staging and production imports are not supported.

## Build and launch

    .\mvnw.cmd -o clean package "-DskipTests"

    $jar = (Resolve-Path ".\target\backend-0.0.1-SNAPSHOT.jar").Path

    $launcher = @(
        "-Dloader.main=com.pharmassist.excipientimport.ExcipientImportApplication"
        "-cp"
        $jar
        "org.springframework.boot.loader.launch.PropertiesLauncher"
    )

    java @launcher --help

## CSV format

UTF-8, maximum 5 MiB.

Required header:

    standard_name,name_tr,parent_standard_name,source_text,kub_url,reviewer_decision

- APPROVED: included.
- REJECTED: skipped.
- PENDING_REVIEW: entire file refused.

An APPROVED label does not independently prove pharmaceutical
review or source reuse permission.

## Dry run

    java @launcher --csv $csv --dry-run

Dry-run is the default mode and never connects to a database.
It validates CSV contents and reports the SHA-256 digest,
entry count, source count and validation errors.

A successful dry-run does not guarantee database compatibility.

## Local apply

Requirements:

- Disposable MySQL 8.4 instance on 127.0.0.1.
- Schema matching pharmassist_excipient_test_[a-z0-9]{8,24}.
- Dedicated user matching excipient_test_[a-z0-9]{8,16}.
- V8 schema and successful V8 migration-history entry.
- Existing dataset and source-document references.
- Trusted PKCS12 certificate store.
- Explicit target, dataset and reviewed CSV hash confirmation.

Environment variables:

- EXCIPIENT_TEST_DB_USERNAME
- EXCIPIENT_TEST_DB_PASSWORD
- EXCIPIENT_TEST_TRUSTSTORE_PATH
- EXCIPIENT_TEST_TRUSTSTORE_PASSWORD

Do not print or commit credentials.

TLS requires VERIFY_IDENTITY and TLS 1.2 or TLS 1.3.
Fallback to the system truststore is disabled.

    $confirmation = "${schema}@127.0.0.1:${port}:${dataset}:${reviewedHash}"

    java @launcher --csv $csv --apply --port $port --database $schema --dataset-id $dataset --confirm $confirmation

Naming restrictions are safeguards, not proof of fixture ownership.
The operator must verify that the database is disposable.
Use least-privilege test credentials, never cloud credentials.

## Transaction and identity guarantees

- One transaction per import plan.
- Repeated imports preserve existing IDs.
- New dataset versions preserve existing identities.
- Missing sources and conflicts cause rollback.
- Retired entries are not reactivated.
- No automatic renaming or merging.
- Operational catalog identities must not be deleted or recycled.

## Exit codes

| Code | Meaning |
| --- | --- |
| 0 | Success |
| 2 | Invalid arguments, file or configuration |
| 3 | CSV validation refused |
| 4 | Database or import failure |

## Verification

Verified locally on 2026-12-17:

- 16 CLI unit and security tests passed.
- 8 importer unit tests passed.
- 6 real MySQL importer integration tests passed.
- Packaged CLI help and dry-run passed.
- Independent CSV SHA-256 verification passed.
- Real CLI import inserted two entries and two source links.
- Repeated import preserved IDs without duplicate rows.
- Missing source caused complete rollback.
- Untrusted TLS certificate caused connection failure.
- Trusted TLS connectivity was restored.
- Temporary Docker resources were removed.
- Existing unrelated containers were preserved.

The CLI smoke fixture applied migration SQL directly and used
a synthetic V8 history record. Flyway verification was separate.

No Azure or Render connection was made.
No real medication or patient data was imported.

## Remaining release gates

Real excipient catalog loading requires source reuse permission,
data-owner approval and pharmaceutical review.

Staging and production require a separately reviewed operational
import mechanism.

Local CLI verification does not establish full FR-1.4 completion.
