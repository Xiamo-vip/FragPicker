-- Explicit preview/confirmation only. No historical jobs are created by this migration.
CREATE TABLE index_backfill_batches (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    idempotency_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    selection_json JSON NOT NULL,
    from_date DATE NOT NULL,
    to_date DATE NOT NULL,
    state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DRAFT',
    revision BIGINT NOT NULL DEFAULT 0,
    error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    active_owner BIGINT NULL,
    expires_at DATETIME(3) NOT NULL,
    due_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    completed_at DATETIME(3) NULL,
    UNIQUE KEY uk_batch_key(user_id,idempotency_key),
    UNIQUE KEY uk_batch_active_owner(active_owner),
    KEY ix_batch_owner(user_id,id),
    KEY ix_batch_due(state,due_at,id),
    CONSTRAINT fk_batch_owner FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT ck_batch_dates CHECK(from_date<=to_date),
    CONSTRAINT ck_batch_revision CHECK(revision>=0),
    CONSTRAINT ck_batch_state CHECK(state IN ('DRAFT','PENDING','RUNNING','PAUSED','COMPLETED','COMPLETED_WITH_ERRORS','CANCELLED')),
    CONSTRAINT ck_batch_active CHECK((state IN ('PENDING','RUNNING','PAUSED') AND active_owner=user_id AND active_owner IS NOT NULL)
        OR (state IN ('DRAFT','COMPLETED','COMPLETED_WITH_ERRORS','CANCELLED') AND active_owner IS NULL)),
    CONSTRAINT ck_batch_completion CHECK((state IN ('COMPLETED','COMPLETED_WITH_ERRORS','CANCELLED'))=(completed_at IS NOT NULL))
) ENGINE=InnoDB;

CREATE TABLE index_backfill_items (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    batch_id BIGINT NOT NULL,
    ordinal INT NOT NULL,
    fragment_id BIGINT NULL,
    task_id BIGINT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt INT NOT NULL DEFAULT 0,
    reason VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    active_batch BIGINT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_batch_ordinal(batch_id,ordinal),
    UNIQUE KEY uk_batch_video(batch_id,fragment_id),
    UNIQUE KEY uk_batch_task(task_id),
    UNIQUE KEY uk_batch_active_item(active_batch),
    KEY ix_batch_item_state(batch_id,state,ordinal),
    CONSTRAINT fk_item_batch FOREIGN KEY(batch_id) REFERENCES index_backfill_batches(id) ON DELETE CASCADE,
    CONSTRAINT fk_item_fragment FOREIGN KEY(fragment_id) REFERENCES fragments(id) ON DELETE SET NULL,
    CONSTRAINT fk_item_task FOREIGN KEY(task_id) REFERENCES backfill_jobs(id) ON DELETE SET NULL,
    CONSTRAINT ck_batch_item_state CHECK(state IN ('QUEUED','ACTIVE','SUCCEEDED','FAILED','SKIPPED','CANCELLED')),
    CONSTRAINT ck_batch_item_attempt CHECK(ordinal>0 AND attempt>=0),
    CONSTRAINT ck_batch_item_active CHECK((state='ACTIVE' AND active_batch=batch_id AND active_batch IS NOT NULL)
        OR (state<>'ACTIVE' AND active_batch IS NULL))
) ENGINE=InnoDB;
