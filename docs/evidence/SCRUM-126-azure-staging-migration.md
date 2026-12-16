# SCRUM-126 - Azure Staging V3/V4 Migration Evidence

## 1. Execution Summary

- Task: SCRUM-126 / P-40c
- Operator: Aycan Kurt
- Execution date: 2026-12-15
- Environment: Azure MySQL Staging
- Database: pharmassist_staging
- Database engine: MySQL 8.4
- Previous schema version: 2.1
- Final schema version: 4
- Result: SUCCESS

## 2. Migration Artifact

- Source commit: f597a574193ac79a5cbda600b108ca9f760d87f6
- Docker image ID:
  sha256:88b45d8044faa64c435ce13add4972e0cf2deb847fa579ecfdab0c405f1a3ec3
- Migration SQL files were compared against the source files.
- All five packaged migration files matched.
- V5 was not included in the migration artifact.
- Migration executed using the dedicated MigrationApplication.

## 3. Pre-Migration Backup and Recovery

- Backup name: scrum126-pre-v3-v4-migration-20261215
- Backup status: Completed
- Created: 2026-12-15 11:10:31 UTC
- Expiration: 2026-12-22 11:10:31 UTC
- Configured backup retention: 7 days
- Backup restoration was not performed or tested.

If recovery becomes necessary, restore to a separate Azure
MySQL server and validate schema, data, permissions and
application compatibility before redirecting connections.

Recovery time and recovery point objectives were not tested.

## 4. Pre-Migration Flyway History

| Version | Checksum | Success |
|---------|----------|---------|
| 1 | 1238033334 | 1 |
| 2 | 270210483 | 1 |
| 2.1 | -1481248648 | 1 |

- Total base tables: 13
- Application table privileges: 49
- Migrator account locked: Yes
- Failed migration records: 0

## 5. Migration Execution

Execution started at approximately 20:46:01 UTC.

Sanitized application log excerpts:

    Successfully validated 5 migrations
    Current version of schema: 2.1
    Migrating schema to version 3
    Migrating schema to version 4
    Successfully applied 2 migrations
    Successfully validated 5 migrations
    Controlled migration completed [MIGRATION_COMPLETE]

- Final schema version: 4
- Migration exit code: 0
- Migrator re-lock exit code: 0

## 6. Post-Migration Flyway History

| Version | Checksum | Success |
|---------|----------|---------|
| 1 | 1238033334 | 1 |
| 2 | 270210483 | 1 |
| 2.1 | -1481248648 | 1 |
| 3 | 871703047 | 1 |
| 4 | 772848217 | 1 |

All expected checksums matched.
No failed Flyway records were present.

## 7. Database Schema Verification

Total base tables: 15.

New tables verified:

### medication_section_coverage

- Composite primary key: medication_id, section
- Coverage status and section enumerations
- Source provenance foreign key
- Non-empty source section check constraint

### validation_record

- Primary key: validation_id
- Medication and dataset version foreign keys
- Review lookup index
- Non-empty reviewer check constraint
- Non-empty JSON array check for checked_fields

Table definitions were inspected using SHOW CREATE TABLE.

## 8. Application Account Permissions

Table-scoped SELECT, INSERT, UPDATE and DELETE privileges
were granted on:

- medication_section_coverage
- validation_record

Verification results:

| Metric | Before | After |
|--------|--------|-------|
| DML-enabled tables | 12 | 14 |
| Table-level DML privileges | 48 | 56 |
| Flyway history SELECT privilege | 1 | 1 |
| Total table privileges | 49 | 57 |

No additional schema-changing privileges were granted.

## 9. Security Verification

- Application account locked: No
- Migrator account locked: Yes
- Existing migrator privileges preserved.
- TLS certificate and hostname verification enabled.
- Administrative verification connection used TLS 1.3.

Locked migrator authentication test:

    ERROR 3118 (HY000): Account is locked.
    LOCK_TEST_EXIT_CODE=1

Result: PASS

The account correctly rejected authentication after migration.

## 10. Incident and Resolution

The first migration attempt failed during truststore
configuration validation with TRUSTSTORE_PASSWORD.

Actions taken:

- Migrator account immediately re-locked.
- Flyway history verified as unchanged.
- Existing truststore tested locally.
- A separate PKCS12 truststore created.
- A cryptographically random password generated.
- Both trusted root certificate fingerprints verified.
- Local Keytool verification passed.
- Isolated Docker truststore verification passed.
- Migration arguments updated.
- Controlled migration successfully completed.
- Migrator account re-locked and independently tested.

The original password mismatch cause was not conclusively
established. The replacement truststore resolved the failure.

No database restoration was required.

## 11. Scope and Remaining Work

- V5 authentication migration was intentionally excluded.
- No sample data was imported.
- No Render deployment was performed.
- Backend runtime compatibility and integration smoke tests
  remain part of the subsequent deployment workflow.
- Potential temporary runtime incompatibility during the
  database-to-deployment interval was acknowledged by the operator.
- V5 requires a separate reviewed migration procedure.

## 12. Final Result

All technical acceptance checks for the SCRUM-126 V3/V4
Azure staging migration passed.

Implemented and verified by Aycan Kurt.
