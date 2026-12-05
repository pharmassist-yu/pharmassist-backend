-- SCRUM-110: track each imported sample within its dataset version.
CREATE TABLE sample_medication_import (
    dataset_version_id BIGINT NOT NULL,
    sample_id VARCHAR(100) NOT NULL,
    payload_sha256 CHAR(64) NOT NULL,
    medication_id BIGINT NULL,
    PRIMARY KEY (dataset_version_id, sample_id),
    UNIQUE KEY uq_sample_import_medication (medication_id),
    FOREIGN KEY (dataset_version_id) REFERENCES dataset_version (dataset_version_id),
    FOREIGN KEY (medication_id) REFERENCES medication_product (medication_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
