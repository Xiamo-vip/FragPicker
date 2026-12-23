-- Durable semantic action jobs and provenance only; no historical tasks, calls, usage or practice events synthesized.
CREATE TABLE action_ai_jobs (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    segment_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    input_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pricing_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    input_json JSON NOT NULL,
    algorithm_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    call_state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'NOT_STARTED',
    due_at DATETIME(3) NOT NULL,
    lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_expires_at DATETIME(3) NULL,
    response_text MEDIUMTEXT NULL,
    error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_action_ai_request(user_id,request_key),
    KEY ix_action_ai_owner(user_id,id),
    KEY ix_action_ai_due(state,due_at,id),
    KEY ix_action_ai_reclaim(state,lease_expires_at,id),
    CONSTRAINT fk_action_ai_segment FOREIGN KEY(segment_id,user_id,fragment_id)
        REFERENCES knowledge_segments(id,user_id,fragment_id) ON DELETE CASCADE,
    CONSTRAINT ck_action_ai_state CHECK(state IN ('PENDING','RUNNING','BUDGET_WAIT','SUCCEEDED','FAILED','CANCELLED','UNKNOWN')
        AND call_state IN ('NOT_STARTED','STARTED','RESPONSE_SAVED') AND revision>=1),
    CONSTRAINT ck_action_ai_input CHECK(JSON_TYPE(input_json)='OBJECT' AND CHAR_LENGTH(CAST(input_json AS CHAR))<=65536),
    CONSTRAINT ck_action_ai_lease CHECK((state='RUNNING' AND lease_token IS NOT NULL AND lease_expires_at IS NOT NULL)
        OR (state<>'RUNNING' AND lease_token IS NULL AND lease_expires_at IS NULL)),
    CONSTRAINT ck_action_ai_response CHECK((call_state='RESPONSE_SAVED' AND response_text IS NOT NULL AND CHAR_LENGTH(response_text)<=32768)
        OR (call_state<>'RESPONSE_SAVED' AND response_text IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
-- Link new admissions only; preserve existing task snapshots and all historical usage.
ALTER TABLE action_ai_jobs ADD COLUMN usage_id BIGINT NULL,
    ADD COLUMN model VARCHAR(128) NULL,
    ADD UNIQUE KEY uk_action_ai_usage(usage_id),
    ADD CONSTRAINT fk_action_ai_usage FOREIGN KEY(usage_id) REFERENCES model_usage(id) ON DELETE SET NULL;

ALTER TABLE action_items DROP CHECK ck_action_state, DROP CHECK ck_action_suggestion,
    ADD UNIQUE KEY uk_action_source_binding(id,user_id,segment_id,fragment_id),
    ADD CONSTRAINT ck_action_state CHECK(revision>=1 AND origin IN ('USER_CREATED','USER_REVIEWED_LOCAL','USER_REVIEWED_MODEL')
        AND status IN ('OPEN','COMPLETED')
        AND ((status='OPEN' AND completed_at IS NULL) OR (status='COMPLETED' AND completed_at IS NOT NULL AND CHAR_LENGTH(TRIM(result_note))>0))),
    ADD CONSTRAINT ck_action_suggestion CHECK(
        (deleted_at IS NOT NULL AND suggestion_version IS NULL AND suggestion_index IS NULL AND suggestion_fingerprint IS NULL)
        OR (deleted_at IS NULL AND (
            (origin='USER_CREATED' AND suggestion_version IS NULL AND suggestion_index IS NULL AND suggestion_fingerprint IS NULL)
            OR (origin IN ('USER_REVIEWED_LOCAL','USER_REVIEWED_MODEL') AND suggestion_version IS NOT NULL AND CHAR_LENGTH(suggestion_version) BETWEEN 1 AND 64
                AND suggestion_index IS NOT NULL AND suggestion_index BETWEEN 0 AND 4 AND suggestion_fingerprint IS NOT NULL)
        )));
ALTER TABLE action_ai_jobs ADD UNIQUE KEY uk_action_ai_binding(id,user_id,segment_id,fragment_id);
CREATE TABLE action_model_origins (
    action_id BIGINT NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    segment_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    job_revision BIGINT NOT NULL,
    candidate_index INT NOT NULL,
    candidate_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(3) NOT NULL,
    KEY ix_action_model_job(job_id,user_id),
    CONSTRAINT fk_action_model_task FOREIGN KEY(action_id,user_id,segment_id,fragment_id)
        REFERENCES action_items(id,user_id,segment_id,fragment_id) ON DELETE CASCADE,
    CONSTRAINT fk_action_model_job FOREIGN KEY(job_id,user_id,segment_id,fragment_id)
        REFERENCES action_ai_jobs(id,user_id,segment_id,fragment_id) ON DELETE CASCADE,
    CONSTRAINT ck_action_model_origin CHECK(job_revision>=1 AND candidate_index BETWEEN 0 AND 4)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
