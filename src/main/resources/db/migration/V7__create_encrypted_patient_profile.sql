-- SCRUM-133. Proposed V7 pending coordination with SCRUM-130 before release.
-- Each sealed_payload contains one independently authenticated envelope. Clinical
-- references, list declarations and doses are never stored in plaintext columns.
CREATE TABLE patient_health_profile (
    account_id BIGINT NOT NULL,
    row_version BIGINT NOT NULL,
    sealed_payload MEDIUMBLOB NOT NULL,
    PRIMARY KEY (account_id),
    CONSTRAINT fk_health_profile_owner FOREIGN KEY (account_id) REFERENCES user_account (account_id),
    CONSTRAINT ck_health_profile_version CHECK (row_version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Independent aggregate roots: lists can be recorded before demographics.
CREATE TABLE patient_profile_list_state (
    account_id BIGINT NOT NULL,
    list_kind VARCHAR(16) COLLATE utf8mb4_bin NOT NULL,
    row_version BIGINT NOT NULL,
    sealed_payload MEDIUMBLOB NOT NULL,
    PRIMARY KEY (account_id, list_kind),
    CONSTRAINT fk_profile_list_owner FOREIGN KEY (account_id) REFERENCES user_account (account_id),
    CONSTRAINT ck_profile_list_kind CHECK (list_kind IN ('CONDITION','ACTIVE','EXCIPIENT','MEDICATION')),
    CONSTRAINT ck_profile_list_version CHECK (row_version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE patient_profile_entry (
    account_id BIGINT NOT NULL,
    list_kind VARCHAR(16) COLLATE utf8mb4_bin NOT NULL,
    entry_id CHAR(36) COLLATE utf8mb4_bin NOT NULL,
    row_version BIGINT NOT NULL,
    sealed_payload MEDIUMBLOB NOT NULL,
    PRIMARY KEY (account_id, list_kind, entry_id),
    CONSTRAINT fk_profile_entry_list FOREIGN KEY (account_id, list_kind)
        REFERENCES patient_profile_list_state (account_id, list_kind),
    CONSTRAINT ck_profile_entry_version CHECK (row_version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
