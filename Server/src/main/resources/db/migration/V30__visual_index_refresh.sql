-- Event-driven only: do not scan or enqueue historical libraries during migration.
ALTER TABLE backfill_jobs ADD COLUMN origin VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'MANUAL',
    ADD CONSTRAINT ck_backfill_origin CHECK(origin IN ('MANUAL','VISUAL'));
CREATE TABLE visual_index_refresh (
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    handled_revision BIGINT NOT NULL DEFAULT 0,
    observed_task_id BIGINT NULL,
    visual_epoch DATETIME(3) NULL,
    due_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    last_reason VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    PRIMARY KEY(user_id,fragment_id),
    KEY ix_visual_refresh_due(due_at,user_id,fragment_id),
    CONSTRAINT fk_refresh_fragment FOREIGN KEY(fragment_id,user_id) REFERENCES fragments(id,user_id) ON DELETE CASCADE,
    CONSTRAINT fk_refresh_observed FOREIGN KEY(observed_task_id) REFERENCES backfill_jobs(id) ON DELETE SET NULL,
    CONSTRAINT ck_refresh_revision CHECK(revision>0 AND handled_revision>=0 AND handled_revision<=revision)
) ENGINE=InnoDB;
