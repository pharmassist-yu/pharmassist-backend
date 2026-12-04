-- P-12b (SCRUM-109): core tables from the P-12a medication data schema.
CREATE TABLE pharmaceutical_form (
    form_id BIGINT NOT NULL AUTO_INCREMENT,
    code VARCHAR(50) NOT NULL,
    name_tr VARCHAR(255) NOT NULL,
    name_en VARCHAR(255),
    edqm_code VARCHAR(50),
    PRIMARY KEY (form_id),
    UNIQUE KEY uq_pharmaceutical_form_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE route_of_administration (
    route_id BIGINT NOT NULL AUTO_INCREMENT,
    code VARCHAR(50) NOT NULL,
    name_tr VARCHAR(255) NOT NULL,
    name_en VARCHAR(255),
    PRIMARY KEY (route_id),
    UNIQUE KEY uq_administration_route_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE unit (
    unit_id BIGINT NOT NULL AUTO_INCREMENT,
    code VARCHAR(30) COLLATE utf8mb4_bin NOT NULL,
    dimension ENUM('MASS', 'VOLUME', 'AMOUNT', 'IU', 'TIME', 'COUNT') NOT NULL,
    factor_to_base DECIMAL(30,15) NOT NULL,
    PRIMARY KEY (unit_id),
    UNIQUE KEY uq_unit_code (code),
    CONSTRAINT ck_unit_factor_positive CHECK (factor_to_base > 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE active_ingredient (
    ingredient_id BIGINT NOT NULL AUTO_INCREMENT,
    standard_name VARCHAR(255) NOT NULL,
    name_tr VARCHAR(255) NOT NULL,
    moiety_ingredient_id BIGINT,
    atc_code VARCHAR(10),
    PRIMARY KEY (ingredient_id),
    UNIQUE KEY uq_active_ingredient_standard_name (standard_name),
    CONSTRAINT fk_active_ingredient_moiety
        FOREIGN KEY (moiety_ingredient_id) REFERENCES active_ingredient (ingredient_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE dataset_version (
    dataset_version_id BIGINT NOT NULL AUTO_INCREMENT,
    version_label VARCHAR(20) NOT NULL,
    released_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    notes TEXT,
    PRIMARY KEY (dataset_version_id),
    UNIQUE KEY uq_dataset_version_label (version_label)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE source_document (
    source_id BIGINT NOT NULL AUTO_INCREMENT,
    document_type ENUM('SMPC_KUB', 'PIL_KT') NOT NULL,
    title VARCHAR(255) NOT NULL,
    url TEXT NOT NULL,
    document_version_date DATE NOT NULL,
    access_date DATE NOT NULL,
    last_review_date DATE NOT NULL,
    file_sha256 CHAR(64) NOT NULL,
    stored_copy_path TEXT,
    language CHAR(2) NOT NULL DEFAULT 'tr',
    reuse_terms_note TEXT,
    superseded_by_source_id BIGINT,
    PRIMARY KEY (source_id),
    CONSTRAINT fk_source_document_superseded_by
        FOREIGN KEY (superseded_by_source_id) REFERENCES source_document (source_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE medication_product (
    medication_id BIGINT NOT NULL AUTO_INCREMENT,
    product_name VARCHAR(255) NOT NULL,
    form_id BIGINT NOT NULL,
    is_combination BOOLEAN NOT NULL,
    marketing_auth_holder VARCHAR(255),
    licence_number VARCHAR(50),
    primary_source_id BIGINT NOT NULL,
    name_status ENUM('VERIFIED', 'UNVERIFIED', 'AMBIGUOUS') NOT NULL DEFAULT 'UNVERIFIED',
    form_status ENUM('VERIFIED', 'UNVERIFIED', 'AMBIGUOUS') NOT NULL DEFAULT 'UNVERIFIED',
    route_status ENUM('VERIFIED', 'UNVERIFIED', 'AMBIGUOUS') NOT NULL DEFAULT 'UNVERIFIED',
    validation_status ENUM('DRAFT', 'IN_REVIEW', 'VERIFIED', 'REJECTED', 'WITHDRAWN') NOT NULL DEFAULT 'DRAFT',
    last_review_date DATE,
    dataset_version_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (medication_id),
    KEY ix_medication_product_name (product_name),
    CONSTRAINT fk_medication_product_form
        FOREIGN KEY (form_id) REFERENCES pharmaceutical_form (form_id),
    CONSTRAINT fk_medication_product_primary_source
        FOREIGN KEY (primary_source_id) REFERENCES source_document (source_id),
    CONSTRAINT fk_medication_product_dataset_version
        FOREIGN KEY (dataset_version_id) REFERENCES dataset_version (dataset_version_id),
    CONSTRAINT ck_medication_product_combination CHECK (is_combination IN (0, 1)),
    CONSTRAINT ck_medication_product_verified_review
        CHECK (validation_status <> 'VERIFIED' OR last_review_date IS NOT NULL)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE medication_source (
    medication_id BIGINT NOT NULL,
    source_id BIGINT NOT NULL,
    PRIMARY KEY (medication_id, source_id),
    CONSTRAINT fk_medication_source_product
        FOREIGN KEY (medication_id) REFERENCES medication_product (medication_id),
    CONSTRAINT fk_medication_source_document
        FOREIGN KEY (source_id) REFERENCES source_document (source_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE medication_route (
    medication_id BIGINT NOT NULL,
    route_id BIGINT NOT NULL,
    source_id BIGINT NOT NULL,
    source_section VARCHAR(30) NOT NULL,
    PRIMARY KEY (medication_id, route_id),
    CONSTRAINT fk_medication_route_route
        FOREIGN KEY (route_id) REFERENCES route_of_administration (route_id),
    CONSTRAINT fk_medication_route_product_source
        FOREIGN KEY (medication_id, source_id) REFERENCES medication_source (medication_id, source_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE medication_active_ingredient (
    medication_id BIGINT NOT NULL,
    ingredient_id BIGINT NOT NULL,
    strength_value DECIMAL(14,6) NOT NULL,
    strength_unit_id BIGINT NOT NULL,
    per_value DECIMAL(14,6),
    per_unit_id BIGINT,
    concentration_basis ENUM('PER_UNIT_DOSE', 'PER_VOLUME', 'PER_MASS', 'PER_TIME', 'PER_ACTUATION') NOT NULL,
    strength_basis_ingredient_id BIGINT,
    strength_text_source VARCHAR(255) NOT NULL,
    normalized_strength DECIMAL(20,9) NOT NULL,
    source_id BIGINT NOT NULL,
    source_section VARCHAR(30) NOT NULL,
    source_excerpt_tr TEXT,
    verification_status ENUM('VERIFIED', 'UNVERIFIED', 'AMBIGUOUS') NOT NULL DEFAULT 'UNVERIFIED',
    dataset_version_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (medication_id, ingredient_id),
    CONSTRAINT fk_medication_ingredient_ingredient
        FOREIGN KEY (ingredient_id) REFERENCES active_ingredient (ingredient_id),
    CONSTRAINT fk_medication_ingredient_strength_unit
        FOREIGN KEY (strength_unit_id) REFERENCES unit (unit_id),
    CONSTRAINT fk_medication_ingredient_per_unit
        FOREIGN KEY (per_unit_id) REFERENCES unit (unit_id),
    CONSTRAINT fk_medication_ingredient_strength_basis
        FOREIGN KEY (strength_basis_ingredient_id) REFERENCES active_ingredient (ingredient_id),
    CONSTRAINT fk_medication_ingredient_product_source
        FOREIGN KEY (medication_id, source_id) REFERENCES medication_source (medication_id, source_id),
    CONSTRAINT fk_medication_ingredient_dataset_version
        FOREIGN KEY (dataset_version_id) REFERENCES dataset_version (dataset_version_id),
    CONSTRAINT ck_medication_ingredient_strength_positive
        CHECK (strength_value > 0 AND normalized_strength > 0),
    CONSTRAINT ck_medication_ingredient_denominator
        CHECK (
            (concentration_basis = 'PER_UNIT_DOSE' AND per_value IS NULL AND per_unit_id IS NULL)
            OR (per_value IS NOT NULL AND per_value > 0 AND per_unit_id IS NOT NULL)
        )
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
