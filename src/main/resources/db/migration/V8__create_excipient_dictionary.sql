-- SCRUM-133 FR-1.4. Standardized excipients for EXCIPIENT allergies. Created empty: rows are
-- loaded only after the data owner approves the standardization of KÜB 6.1 names.
-- IDs are never reused. Withdraw an entry with retired = TRUE instead of deleting it,
-- because encrypted patient selections keep referring to excipient_id.
CREATE TABLE excipient (
    excipient_id BIGINT NOT NULL AUTO_INCREMENT,
    standard_name VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
    name_tr VARCHAR(255) NOT NULL,
    parent_excipient_id BIGINT NULL,
    dataset_version_id BIGINT NOT NULL,
    retired BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (excipient_id),
    UNIQUE KEY uq_excipient_standard_name (standard_name),
    CONSTRAINT fk_excipient_parent FOREIGN KEY (parent_excipient_id) REFERENCES excipient (excipient_id),
    CONSTRAINT fk_excipient_dataset_version FOREIGN KEY (dataset_version_id) REFERENCES dataset_version (dataset_version_id),
    CONSTRAINT ck_excipient_standard_name CHECK (CHAR_LENGTH(TRIM(standard_name)) > 0),
    CONSTRAINT ck_excipient_name_tr CHECK (CHAR_LENGTH(TRIM(name_tr)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Traceability to the reviewed KÜB section 6.1 text each standardized entry came from.
CREATE TABLE excipient_source (
    excipient_id BIGINT NOT NULL,
    source_id BIGINT NOT NULL,
    source_text VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
    PRIMARY KEY (excipient_id, source_id, source_text),
    CONSTRAINT fk_excipient_source_excipient FOREIGN KEY (excipient_id) REFERENCES excipient (excipient_id),
    CONSTRAINT fk_excipient_source_document FOREIGN KEY (source_id) REFERENCES source_document (source_id),
    CONSTRAINT ck_excipient_source_text CHECK (CHAR_LENGTH(TRIM(source_text)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
