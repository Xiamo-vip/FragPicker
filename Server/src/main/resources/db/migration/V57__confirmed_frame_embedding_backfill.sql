-- Explicit per-video CPU upgrades only. No historical job is automatically created.
CREATE TABLE visual_embedding_backfills (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    model_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    revision BIGINT NOT NULL DEFAULT 1,
    next_index INT NOT NULL DEFAULT 0,
    total_frames INT NOT NULL,
    snapshot_json JSON NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_expires_at DATETIME(3) NULL,
    due_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    active_fragment BIGINT NULL,
    UNIQUE KEY uk_frame_backfill_request(user_id,request_key),
    UNIQUE KEY uk_frame_backfill_active(user_id,active_fragment,model_version),
    KEY ix_frame_backfill_queue(state,due_at,id),
    KEY ix_frame_backfill_owner(user_id,id),
    CONSTRAINT fk_frame_backfill_video FOREIGN KEY(fragment_id,user_id)
        REFERENCES fragments(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_frame_backfill_state CHECK(state IN ('PENDING','RUNNING','PAUSED','SUCCEEDED','FAILED','CANCELLED')),
    CONSTRAINT ck_frame_backfill_active CHECK((state IN ('PENDING','RUNNING','PAUSED') AND active_fragment IS NOT NULL AND active_fragment=fragment_id)
        OR (state IN ('SUCCEEDED','FAILED','CANCELLED') AND active_fragment IS NULL)),
    CONSTRAINT ck_frame_backfill_counts CHECK(revision>=1 AND attempts BETWEEN 0 AND 3
        AND total_frames BETWEEN 1 AND 60 AND next_index BETWEEN 0 AND total_frames
        AND (state<>'SUCCEEDED' OR next_index=total_frames)
        AND (state NOT IN ('PENDING','RUNNING','PAUSED') OR next_index<total_frames)),
    CONSTRAINT ck_frame_backfill_snapshot CHECK(JSON_TYPE(snapshot_json)='ARRAY'
        AND JSON_LENGTH(snapshot_json)=total_frames),
    CONSTRAINT ck_frame_backfill_lease CHECK((state='RUNNING' AND lease_token IS NOT NULL AND lease_expires_at IS NOT NULL)
        OR (state<>'RUNNING' AND lease_token IS NULL AND lease_expires_at IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
