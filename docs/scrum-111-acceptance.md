# SCRUM-111 traceability acceptance test

`Scrum119TraceabilityAcceptance` reads the 20 SCRUM-119 products, their source documents,
their section coverage and their documented reviews from the database. Like every other
database test, it runs only against the disposable local MySQL 8.4 fixture created by
`scripts/verify-privilege-separation.ps1`, never against a shared or cloud database. Its class
name does not match Surefire's default includes, so `mvnw clean verify` does not run or skip it.
It runs only when named explicitly, after the samples have been imported.

## Run it

Use a checkout of the data repository that contains the SCRUM-111 sample importer
(`source/sample_import/import_samples.py`, with `--backfill-coverage`) and the 20 JSON files
from SCRUM-119. Python 3 needs `mysql-connector-python` (see the importer's requirements file).
Build the backend image from the commit under test, then run the script from the backend
repository root:

```powershell
docker build -t pharmassist-backend:scrum111-privsep .
powershell -NoProfile -File scripts/verify-privilege-separation.ps1 -Image pharmassist-backend:scrum111-privsep -RunMaven -DataRepository C:\path\to\pharmassist-data
```

If the samples are not in `<DataRepository>\samples\scrum-119`, add
`-Scrum119Samples C:\path\to\scrum-119`.

After the regular `mvnw clean verify` run has migrated the disposable test schema, the script:

1. Imports the 20 samples with dataset version `scrum-119` and then runs the coverage
   backfill on the same files. The importer uses the disposable test account and schema.
   The products are stored as DRAFT and their fields as UNVERIFIED. The backfill writes 60
   section coverage rows.
2. Runs [scripts/scrum-119-reviews.sql](../scripts/scrum-119-reviews.sql). It records one
   documented `APPROVED` review per product and marks only the reviewed product name, form,
   route and ingredient fields VERIFIED. The review attribution and dates were confirmed with
   the sample reviewer. The records keep their overall DRAFT status. The script checks that the
   final query returns 20 before it commits.
3. Runs `mvnw -Dtest=Scrum119TraceabilityAcceptance test` against the same fixture.
4. Exports the importer's unit codes and runs `mvnw -Dtest=MedicationSearchAcceptance test`
   (SCRUM-112), which checks that search applies the same review rules to the 20 samples.
5. Runs `mvnw -Dtest=MedicationDetailsAcceptance test` (SCRUM-113) on the same reviewed
   samples and exported unit codes. It checks the search-to-details IDs and the effective
   verification statuses, including missing approvals and superseding rejections.

The fixture, the test account and all imported data are removed when the script ends. The
importer and the Maven logs are saved in the evidence directory.

## How reviews support verified statuses

The service reports a stored verified status only when the latest validation record
in the product's dataset version that lists the item in `checked_fields` is
`APPROVED`. A later `REJECTED` or `NEEDS_CORRECTION` record supersedes an earlier
approval. Without that support the service reports:

| Stored status | Key in `checked_fields` | Reported without approval |
| --- | --- | --- |
| Record `VERIFIED` | `record` | `IN_REVIEW` |
| Name, form, route `VERIFIED` | `product_name`, `pharmaceutical_form`, `routes` | `UNVERIFIED` |
| Ingredient `VERIFIED` | `active_ingredients` | `UNVERIFIED` |
| Section `EXTRACTED_VERIFIED` | section name, for example `INTERACTIONS` | `EXTRACTED_UNVERIFIED` |
| Section `NONE_DOCUMENTED` | section name, for example `CONTRAINDICATIONS` | `NOT_EXTRACTED` |

V4 adds a composite foreign key so that a validation record can only use the dataset version
of the product it reviews. V4 creates the unique index it needs with `CREATE INDEX` and declares
its keys in `CREATE TABLE`. The restricted migrator therefore applies it with its existing
`CREATE`, `INDEX` and `REFERENCES` privileges, and neither the migrator nor the runtime account
needs `ALTER`.
