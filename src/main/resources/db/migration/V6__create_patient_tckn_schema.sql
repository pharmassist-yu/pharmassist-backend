-- SCRUM-130: TCKN validation and secure storage.
-- Depends on V5 user_account.
-- No plaintext TCKN is stored.

CREATE TABLE patient_tckn (
    account_id BIGINT NOT NULL,
    tckn_encrypted VARBINARY(27) NOT NULL,
    tckn_lookup_hash BINARY(32) NOT NULL,
    encryption_nonce BINARY(12) NOT NULL,
    key_version SMALLINT NOT NULL,
    registered_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),

    PRIMARY KEY (account_id),

    UNIQUE KEY uq_patient_tckn_lookup_hash (tckn_lookup_hash),

    CONSTRAINT fk_patient_tckn_account
        FOREIGN KEY (account_id)
        REFERENCES user_account (account_id),

    CONSTRAINT ck_patient_tckn_ciphertext_length
        CHECK (OCTET_LENGTH(tckn_encrypted) = 27),

    CONSTRAINT ck_patient_tckn_key_version
        CHECK (key_version > 0)

) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;


-- Persistent account-based rate limiting for TCKN registration.
CREATE TABLE tckn_rate_limit (
    account_id BIGINT NOT NULL,
    window_started_at DATETIME(6) NOT NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    blocked_until DATETIME(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),

    PRIMARY KEY (account_id),

    KEY ix_tckn_rate_limit_window_started_at (window_started_at),

    CONSTRAINT fk_tckn_rate_limit_account
        FOREIGN KEY (account_id)
        REFERENCES user_account (account_id),

    CONSTRAINT ck_tckn_rate_limit_attempt_count
        CHECK (attempt_count >= 0)

) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
