-- SCRUM-111: documented review history (P-12a Section 3.13).
-- The controlled migrator has CREATE, INDEX and REFERENCES but no ALTER. The unique index
-- is therefore created with CREATE INDEX, and the foreign keys are declared in CREATE TABLE.
-- The composite key ties each review to the dataset version of the product it reviews.
CREATE UNIQUE INDEX uq_medication_product_dataset_version
    ON medication_product (medication_id, dataset_version_id);

CREATE TABLE validation_record (
    validation_id BIGINT NOT NULL AUTO_INCREMENT,
    medication_id BIGINT NOT NULL,
    reviewer VARCHAR(100) NOT NULL,
    review_date DATE NOT NULL,
    outcome ENUM('APPROVED', 'REJECTED', 'NEEDS_CORRECTION') NOT NULL,
    checked_fields JSON NOT NULL,
    issues TEXT,
    dataset_version_id BIGINT NOT NULL,
    PRIMARY KEY (validation_id),
    KEY ix_validation_record_review (medication_id, dataset_version_id, review_date, validation_id),
    CONSTRAINT fk_validation_record_product_version
        FOREIGN KEY (medication_id, dataset_version_id)
        REFERENCES medication_product (medication_id, dataset_version_id),
    CONSTRAINT fk_validation_record_dataset_version
        FOREIGN KEY (dataset_version_id) REFERENCES dataset_version (dataset_version_id),
    CONSTRAINT ck_validation_record_reviewer CHECK (CHAR_LENGTH(TRIM(reviewer)) > 0),
    CONSTRAINT ck_validation_record_checked_fields
        CHECK (JSON_TYPE(checked_fields) = 'ARRAY' AND JSON_LENGTH(checked_fields) > 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
