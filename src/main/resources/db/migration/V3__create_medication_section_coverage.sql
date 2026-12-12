-- SCRUM-111: retain the outcome of reviewing a specific source section.
CREATE TABLE medication_section_coverage (
    medication_id BIGINT NOT NULL,
    section ENUM(
        'COMPOSITION', 'EXCIPIENTS', 'CONTRAINDICATIONS', 'INTERACTIONS',
        'WARNINGS', 'PREGNANCY_LACTATION', 'FOOD'
    ) NOT NULL,
    coverage_status ENUM(
        'EXTRACTED_VERIFIED', 'EXTRACTED_UNVERIFIED', 'NONE_DOCUMENTED', 'NOT_EXTRACTED'
    ) NOT NULL DEFAULT 'NOT_EXTRACTED',
    source_id BIGINT NOT NULL,
    source_section VARCHAR(30) NOT NULL,
    PRIMARY KEY (medication_id, section),
    CONSTRAINT fk_medication_section_coverage_product_source
        FOREIGN KEY (medication_id, source_id) REFERENCES medication_source (medication_id, source_id),
    CONSTRAINT ck_medication_section_coverage_source_section
        CHECK (CHAR_LENGTH(TRIM(source_section)) > 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
