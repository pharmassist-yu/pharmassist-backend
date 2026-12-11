# SCRUM-111 traceability acceptance test

The opt-in test reads the 20 SCRUM-119 products and their documented reviews from
local MySQL. Use a fresh local database to reproduce the test. Run Flyway through
V5, including the V2.1 import tracking migration.

1. Get the 20 JSON files from [SCRUM-119](https://github.com/pharmassist-yu/pharmassist-data/pull/8).
2. Use the SCRUM-111 importer from the data repository with the dataset version
   `scrum-119`. Run the normal import and then run the same files with
   `--backfill-coverage`. See `source/sample_import/README.md` in that repository.
3. In the same local database, run the SQL below. The field review attribution
   and dates were confirmed with the sample reviewer. These reviews cover product
   identity, formulation, administration route, and composition and strength.
   The imported product records retain their overall DRAFT status.

```sql
START TRANSACTION;

SET @reviewer = CONVERT(0x486174696365204BC3BC627261 USING utf8mb4);
SET @fields = JSON_ARRAY('product_name', 'active_ingredients', 'pharmaceutical_form', 'routes');

INSERT INTO validation_record
    (medication_id, dataset_version_id, reviewer, review_date, outcome, checked_fields)
SELECT t.medication_id, t.dataset_version_id, @reviewer,
       CASE
           WHEN t.sample_id = 'S01' THEN '2026-12-04'
           WHEN t.sample_id IN ('S02', 'S03', 'S07', 'S08') THEN '2026-12-05'
           ELSE '2026-12-07'
       END,
       'APPROVED', @fields
FROM sample_medication_import t
JOIN dataset_version v ON v.dataset_version_id = t.dataset_version_id
WHERE v.version_label = 'scrum-119'
  AND t.sample_id IN (
      'S01', 'S02', 'S03', 'S04', 'S05', 'S07', 'S08', 'S09', 'S10', 'S11',
      'S13', 'S14', 'S15', 'S16', 'S17', 'S18', 'S19', 'S20', 'S21', 'S22'
  )
  AND NOT EXISTS (
      SELECT 1 FROM validation_record r
      WHERE r.medication_id = t.medication_id
        AND r.dataset_version_id = t.dataset_version_id
  );

UPDATE medication_product p
JOIN validation_record r
  ON r.medication_id = p.medication_id AND r.dataset_version_id = p.dataset_version_id
JOIN dataset_version v ON v.dataset_version_id = p.dataset_version_id
SET p.name_status = 'VERIFIED', p.form_status = 'VERIFIED', p.route_status = 'VERIFIED'
WHERE v.version_label = 'scrum-119' AND r.outcome = 'APPROVED'
  AND HEX(r.reviewer) = HEX(@reviewer)
  AND JSON_CONTAINS(r.checked_fields, @fields);

UPDATE medication_active_ingredient i
JOIN validation_record r
  ON r.medication_id = i.medication_id AND r.dataset_version_id = i.dataset_version_id
JOIN dataset_version v ON v.dataset_version_id = i.dataset_version_id
SET i.verification_status = 'VERIFIED'
WHERE v.version_label = 'scrum-119' AND r.outcome = 'APPROVED'
  AND HEX(r.reviewer) = HEX(@reviewer)
  AND JSON_CONTAINS(r.checked_fields, @fields);

SELECT COUNT(DISTINCT p.medication_id) AS reviewed_draft_products
FROM medication_product p
JOIN validation_record r
  ON r.medication_id = p.medication_id AND r.dataset_version_id = p.dataset_version_id
JOIN dataset_version v ON v.dataset_version_id = p.dataset_version_id
WHERE v.version_label = 'scrum-119' AND p.validation_status = 'DRAFT'
  AND r.outcome = 'APPROVED' AND HEX(r.reviewer) = HEX(@reviewer)
  AND JSON_CONTAINS(r.checked_fields, @fields);
```

Run `COMMIT;` in the same session if the query returns 20 and all statements
succeeded. Run `ROLLBACK;` if the count differs or a statement fails.

From the backend repository, with the backend configured for that local database,
run the following PowerShell command.

```powershell
.\mvnw.cmd "-Dtest=Scrum119TraceabilityTest" "-Dscrum119.acceptance=true" test
```

On local MySQL 8.0.46 the test passed for all 20 samples, including their source
documents, 60 section coverage entries, and field review history.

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

V5 adds a composite foreign key so that a validation record can only use the
dataset version of the product it reviews.
