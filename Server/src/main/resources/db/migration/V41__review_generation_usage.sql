-- Independent receipt; preserve historical purposes and unknown outcomes.
ALTER TABLE review_generation_jobs ADD COLUMN usage_id BIGINT NULL,
    ADD COLUMN model VARCHAR(128) NULL,
    ADD UNIQUE KEY uk_review_generation_usage(usage_id),
    ADD CONSTRAINT fk_review_generation_usage FOREIGN KEY(usage_id) REFERENCES model_usage(id) ON DELETE SET NULL;
