-- Preserve previous usage; deleting a digest clears its source link, not budget history.
ALTER TABLE model_usage ADD COLUMN digest_id BIGINT NULL AFTER fragment_id,
    ADD KEY ix_model_usage_digest(digest_id),
    ADD CONSTRAINT fk_model_usage_digest FOREIGN KEY(digest_id) REFERENCES daily_digests(id) ON DELETE SET NULL;

-- A budget wait owns no live lease and must not contain a potentially paid in-flight call.
ALTER TABLE daily_digests DROP CHECK chk_daily_digest_lease,
    ADD CONSTRAINT chk_daily_digest_lease CHECK (
        (status='RUNNING' AND working_revision>0 AND lease_token IS NOT NULL AND lease_expires_at IS NOT NULL)
        OR (status IN ('QUEUED','READY','FAILED') AND lease_token IS NULL AND lease_expires_at IS NULL)
        OR (status='BUDGET_WAIT' AND working_revision>0 AND working_source_hash IS NOT NULL
            AND in_flight_hash IS NULL AND lease_token IS NULL AND lease_expires_at IS NULL));
