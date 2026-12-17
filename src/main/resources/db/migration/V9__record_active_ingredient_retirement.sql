CREATE TABLE active_ingredient_retirement (
    ingredient_id BIGINT NOT NULL,
    dataset_version_id BIGINT NOT NULL,
    retired_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (ingredient_id),
    CONSTRAINT fk_active_retirement_ingredient FOREIGN KEY (ingredient_id)
        REFERENCES active_ingredient (ingredient_id),
    CONSTRAINT fk_active_retirement_dataset FOREIGN KEY (dataset_version_id)
        REFERENCES dataset_version (dataset_version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
