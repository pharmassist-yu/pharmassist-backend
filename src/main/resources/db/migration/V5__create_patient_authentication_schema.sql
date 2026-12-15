-- SCRUM-132: patient authentication (docs/authentication.md, AUTH-01 to AUTH-06).
-- The controlled migrator has CREATE, INDEX and REFERENCES but no ALTER. All keys, indexes and
-- foreign keys are therefore declared in CREATE TABLE, and nothing is changed later.
-- String columns that take part in a foreign key share one charset and collation (utf8mb4_bin).

-- Accounts. TCKN is deliberately not stored here; the profile module owns it in its own table.
-- The application stores the email trimmed and lowercased; the case-insensitive collation
-- also keeps uniqueness case-insensitive. Only encoded Argon2id hashes are accepted.
CREATE TABLE user_account (
    account_id BIGINT NOT NULL AUTO_INCREMENT,
    email VARCHAR(254) NOT NULL,
    full_name VARCHAR(100) NOT NULL,
    password_hash VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    role ENUM('PATIENT', 'HEALTHCARE_PERSONNEL', 'ADMIN') NOT NULL,
    account_status ENUM('ACTIVE', 'INACTIVE') NOT NULL DEFAULT 'ACTIVE',
    deactivated_at DATETIME(6),
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (account_id),
    UNIQUE KEY uq_user_account_email (email),
    CONSTRAINT ck_user_account_email CHECK (CHAR_LENGTH(TRIM(email)) > 0),
    CONSTRAINT ck_user_account_full_name CHECK (CHAR_LENGTH(TRIM(full_name)) > 0),
    CONSTRAINT ck_user_account_password_hash CHECK (password_hash LIKE '$argon2id$%'),
    CONSTRAINT ck_user_account_deactivation
        CHECK ((account_status = 'INACTIVE') = (deactivated_at IS NOT NULL))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Spring Session 4.2.0 JDBC schema (schema-mysql.sql) with lowercase names. The application sets
-- spring.session.jdbc.table-name=spring_session and overrides the attribute queries to use
-- spring_session_attributes, so names match on every lower_case_table_names setting.
-- primary_id never changes; session ID rotation only updates session_id.
CREATE TABLE spring_session (
    primary_id CHAR(36) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    session_id CHAR(36) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    creation_time BIGINT NOT NULL,
    last_access_time BIGINT NOT NULL,
    max_inactive_interval INT NOT NULL,
    expiry_time BIGINT NOT NULL,
    principal_name VARCHAR(100),
    PRIMARY KEY (primary_id),
    UNIQUE KEY uq_spring_session_session_id (session_id),
    KEY ix_spring_session_expiry_time (expiry_time),
    KEY ix_spring_session_principal_name (principal_name)
) ENGINE = InnoDB ROW_FORMAT = DYNAMIC DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Attribute names are Java map keys, so they compare case-sensitively.
CREATE TABLE spring_session_attributes (
    session_primary_id CHAR(36) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    attribute_name VARCHAR(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    attribute_bytes BLOB NOT NULL,
    PRIMARY KEY (session_primary_id, attribute_name),
    CONSTRAINT fk_spring_session_attributes_session
        FOREIGN KEY (session_primary_id) REFERENCES spring_session (primary_id) ON DELETE CASCADE
) ENGINE = InnoDB ROW_FORMAT = DYNAMIC DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Server-side user-idle deadline (30 minutes since the last qualifying activity, server UTC time).
-- Keyed by the stable primary_id so it survives session ID rotation; removed with its session.
CREATE TABLE auth_session_activity (
    session_primary_id CHAR(36) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    account_id BIGINT NOT NULL,
    last_activity_at DATETIME(6) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (session_primary_id),
    KEY ix_auth_session_activity_account (account_id),
    CONSTRAINT fk_auth_session_activity_session
        FOREIGN KEY (session_primary_id) REFERENCES spring_session (primary_id) ON DELETE CASCADE,
    CONSTRAINT fk_auth_session_activity_account
        FOREIGN KEY (account_id) REFERENCES user_account (account_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Persistent login, registration and anonymous-session limits. Subjects are HMAC-SHA256 values of
-- the normalized email or client IP; no raw email or IP address is stored.
CREATE TABLE auth_rate_limit (
    limit_scope ENUM('LOGIN_ACCOUNT', 'LOGIN_IP', 'REGISTER_IP', 'ANONYMOUS_SESSION_IP') NOT NULL,
    subject_hash BINARY(32) NOT NULL,
    window_started_at DATETIME(6) NOT NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    blocked_until DATETIME(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (limit_scope, subject_hash),
    KEY ix_auth_rate_limit_window_started_at (window_started_at),
    CONSTRAINT ck_auth_rate_limit_attempt_count CHECK (attempt_count >= 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
