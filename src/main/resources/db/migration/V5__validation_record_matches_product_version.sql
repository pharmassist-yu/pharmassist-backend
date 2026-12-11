-- SCRUM-111: a validation record must belong to the dataset version of the
-- medication product it reviews. The single-column foreign keys from V4 allow a
-- record that points to the product and to some other dataset version.
ALTER TABLE medication_product
    ADD UNIQUE KEY uq_medication_product_dataset_version (medication_id, dataset_version_id);

ALTER TABLE validation_record
    ADD CONSTRAINT fk_validation_record_product_version
        FOREIGN KEY (medication_id, dataset_version_id)
        REFERENCES medication_product (medication_id, dataset_version_id);
