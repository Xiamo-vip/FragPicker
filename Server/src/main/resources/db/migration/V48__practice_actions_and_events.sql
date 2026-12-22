-- User-confirmed practice actions. No historical actions, watched time or model output is synthesized.
CREATE TABLE action_items (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    segment_id BIGINT NOT NULL,
    request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    source_revision BIGINT NULL,
    title VARCHAR(200) NOT NULL,
    description TEXT NOT NULL,
    due_date DATE NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'OPEN',
    result_note TEXT NOT NULL,
    origin VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'USER_CREATED',
    revision BIGINT NOT NULL DEFAULT 1,
    completed_at DATETIME(3) NULL,
    deleted_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_action_owner(id,user_id),
    UNIQUE KEY uk_action_request(user_id,request_key),
    KEY ix_action_page(user_id,deleted_at,id),
    KEY ix_action_source(user_id,fragment_id,segment_id,id),
    KEY ix_action_due(user_id,deleted_at,status,due_date,id),
    CONSTRAINT fk_action_source FOREIGN KEY(segment_id,user_id,fragment_id)
        REFERENCES knowledge_segments(id,user_id,fragment_id) ON DELETE CASCADE,
    CONSTRAINT ck_action_state CHECK(revision>=1 AND origin='USER_CREATED' AND status IN ('OPEN','COMPLETED')
        AND ((status='OPEN' AND completed_at IS NULL) OR (status='COMPLETED' AND completed_at IS NOT NULL AND CHAR_LENGTH(TRIM(result_note))>0))),
    CONSTRAINT ck_action_content CHECK((deleted_at IS NULL AND source_revision IS NOT NULL AND source_revision>=1 AND source_fingerprint IS NOT NULL
        AND CHAR_LENGTH(TRIM(title)) BETWEEN 1 AND 200 AND CHAR_LENGTH(description)<=2000 AND CHAR_LENGTH(result_note)<=4000)
        OR (deleted_at IS NOT NULL AND source_revision IS NULL AND source_fingerprint IS NULL
            AND title='' AND description='' AND result_note='' AND due_date IS NULL AND status='OPEN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Hash-only immutable receipts survive soft deletion; source/account hard deletion cascades them.
CREATE TABLE action_event_receipts (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    event_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action_id BIGINT NOT NULL,
    command_kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expected_revision BIGINT NOT NULL,
    result_revision BIGINT NOT NULL,
    applied BOOLEAN NOT NULL,
    received_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_action_event(user_id,event_key),
    UNIQUE KEY uk_action_event_binding(user_id,event_key,action_id),
    KEY ix_action_receipt_owner(action_id,user_id),
    CONSTRAINT fk_action_receipt FOREIGN KEY(action_id,user_id) REFERENCES action_items(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_action_receipt CHECK(command_kind IN ('EDIT','STATUS','SOURCE') AND expected_revision>=1
        AND result_revision>=expected_revision)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Initial learning-event domain: self-reported practice transitions only, not viewing/FSRS/mastery.
CREATE TABLE learning_events (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    action_id BIGINT NOT NULL,
    event_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provenance VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action_revision BIGINT NOT NULL,
    source_revision BIGINT NOT NULL,
    source_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    occurred_at DATETIME(3) NOT NULL,
    received_at DATETIME(3) NOT NULL,
    business_date DATE NOT NULL,
    business_zone VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    UNIQUE KEY uk_learning_action_event(user_id,event_key),
    KEY ix_learning_event_page(user_id,id),
    KEY ix_learning_event_date(user_id,business_date,id),
    CONSTRAINT fk_learning_action FOREIGN KEY(action_id,user_id) REFERENCES action_items(id,user_id) ON DELETE CASCADE,
    CONSTRAINT fk_learning_receipt FOREIGN KEY(user_id,event_key,action_id) REFERENCES action_event_receipts(user_id,event_key,action_id) ON DELETE CASCADE,
    CONSTRAINT ck_learning_practice CHECK(event_kind IN ('PRACTICE_COMPLETED','PRACTICE_REOPENED')
        AND provenance='USER_REPORTED' AND action_revision>=1 AND source_revision>=1 AND business_zone='Asia/Shanghai')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
