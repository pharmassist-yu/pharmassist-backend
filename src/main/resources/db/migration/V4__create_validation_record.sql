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
    FOREIGN KEY (medication_id) REFERENCES medication_product (medication_id),
    FOREIGN KEY (dataset_version_id) REFERENCES dataset_version (dataset_version_id),
    CHECK (CHAR_LENGTH(TRIM(reviewer)) > 0),
    CHECK (JSON_TYPE(checked_fields) = 'ARRAY' AND JSON_LENGTH(checked_fields) > 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
