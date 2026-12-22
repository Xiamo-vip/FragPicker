-- No automatic generation/backfill. Worker and metered admission are separate opt-in integration.
CREATE TABLE review_generation_jobs (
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
    UNIQUE KEY uk_review_generation_request(user_id,request_key),
    KEY ix_review_generation_owner(user_id,id),
    KEY ix_review_generation_queue(state,due_at,id),
    CONSTRAINT fk_review_generation_segment FOREIGN KEY(segment_id,user_id,fragment_id)
        REFERENCES knowledge_segments(id,user_id,fragment_id) ON DELETE CASCADE,
    CONSTRAINT ck_review_generation_state CHECK(state IN ('PENDING','RUNNING','BUDGET_WAIT','SUCCEEDED','FAILED','CANCELLED','UNKNOWN')
        AND call_state IN ('NOT_STARTED','STARTED','RESPONSE_SAVED') AND revision>=1),
    CONSTRAINT ck_review_generation_input CHECK(JSON_TYPE(input_json)='OBJECT'),
    CONSTRAINT ck_review_generation_lease CHECK((lease_token IS NULL AND lease_expires_at IS NULL) OR (lease_token IS NOT NULL AND lease_expires_at IS NOT NULL)),
    CONSTRAINT ck_review_generation_response CHECK((call_state='RESPONSE_SAVED' AND response_text IS NOT NULL AND CHAR_LENGTH(response_text)<=32768)
        OR (call_state<>'RESPONSE_SAVED' AND response_text IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
