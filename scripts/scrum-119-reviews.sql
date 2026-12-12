-- SCRUM-111 acceptance: record the documented SCRUM-119 field reviews and mark the reviewed
-- fields VERIFIED. Run against a database where the 20 SCRUM-119 samples were imported and
-- their coverage backfilled with dataset version scrum-119. The products keep their DRAFT
-- record status. The last statement must return 20; otherwise roll back instead of committing.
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
