-- Existing manifests stay readable while CPU embeddings are rebuilt off-transaction.
CREATE TABLE backfill_jobs (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    idempotency_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'INDEX',
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    revision BIGINT NOT NULL DEFAULT 0,
    attempts INT NOT NULL DEFAULT 0,
    processed_chunks INT NOT NULL DEFAULT 0,
    total_chunks INT NOT NULL DEFAULT 0,
    error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    completed_at DATETIME(3),
    active_fragment BIGINT NULL,
    UNIQUE KEY uk_backfill_key(user_id,idempotency_key),
    UNIQUE KEY uk_backfill_active(user_id,active_fragment),
    KEY ix_backfill_owner(user_id,id),
    CONSTRAINT fk_backfill_fragment FOREIGN KEY(fragment_id,user_id) REFERENCES fragments(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_backfill_kind CHECK(kind='INDEX'),
    CONSTRAINT ck_backfill_active CHECK((state IN ('PENDING','RUNNING','PAUSED') AND active_fragment=fragment_id AND active_fragment IS NOT NULL)
        OR (state IN ('SUCCEEDED','FAILED','CANCELLED') AND active_fragment IS NULL)),
    CONSTRAINT ck_backfill_state CHECK(state IN ('PENDING','RUNNING','PAUSED','SUCCEEDED','FAILED','CANCELLED')),
    CONSTRAINT ck_backfill_progress CHECK(revision>=0 AND attempts>=0 AND processed_chunks>=0 AND total_chunks>=processed_chunks),
    CONSTRAINT ck_backfill_completion CHECK((state IN ('SUCCEEDED','FAILED','CANCELLED')) = (completed_at IS NOT NULL))
) ENGINE=InnoDB;
ALTER TABLE ingestion_jobs ADD COLUMN index_backfill_id BIGINT NULL,
    ADD CONSTRAINT fk_ingestion_backfill FOREIGN KEY(index_backfill_id) REFERENCES backfill_jobs(id) ON DELETE SET NULL;
