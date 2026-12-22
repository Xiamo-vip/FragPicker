-- Link new admissions only; preserve existing task snapshots and all historical usage.
ALTER TABLE feynman_generation_jobs ADD COLUMN usage_id BIGINT NULL,
    ADD COLUMN model VARCHAR(128) NULL,
    ADD UNIQUE KEY uk_feynman_usage(usage_id),
    ADD CONSTRAINT fk_feynman_usage FOREIGN KEY(usage_id) REFERENCES model_usage(id) ON DELETE SET NULL;
