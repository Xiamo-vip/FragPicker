-- Explicitly confirmed schedules. No historical plan, model call, grading or watched time is synthesized.
CREATE TABLE learning_plans (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    topic_id BIGINT NOT NULL,
    request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    input_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_json JSON NULL,
    algorithm_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    start_date DATE NOT NULL,
    days INT NOT NULL,
    daily_seconds INT NOT NULL,
    original_step_count INT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_plan_owner(id,user_id),
    UNIQUE KEY uk_plan_request(user_id,request_key),
    KEY ix_plan_page(user_id,deleted,id),
    KEY ix_plan_topic(user_id,topic_id,id),
    CONSTRAINT fk_plan_topic FOREIGN KEY(topic_id,user_id) REFERENCES learning_topics(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_plan_config CHECK(days BETWEEN 1 AND 28 AND daily_seconds BETWEEN 60 AND 14400
        AND original_step_count BETWEEN 1 AND 600 AND revision>=1),
    CONSTRAINT ck_plan_content CHECK((deleted=TRUE AND request_json IS NULL)
        OR (deleted=FALSE AND request_json IS NOT NULL AND JSON_TYPE(request_json)='OBJECT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE learning_steps (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    plan_id BIGINT NOT NULL,
    ordinal INT NOT NULL,
    day_no INT NOT NULL,
    step_kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    material_key VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fragment_id BIGINT NOT NULL,
    segment_id BIGINT NULL,
    card_id BIGINT NULL,
    estimated_seconds INT NOT NULL,
    completed BOOLEAN NOT NULL DEFAULT FALSE,
    completed_at DATETIME(3) NULL,
    UNIQUE KEY uk_plan_step_owner(id,user_id),
    UNIQUE KEY uk_plan_step_order(plan_id,ordinal),
    KEY ix_step_video(user_id,fragment_id,id),
    CONSTRAINT fk_step_plan FOREIGN KEY(plan_id,user_id) REFERENCES learning_plans(id,user_id) ON DELETE CASCADE,
    CONSTRAINT fk_step_video FOREIGN KEY(fragment_id,user_id) REFERENCES fragments(id,user_id) ON DELETE CASCADE,
    CONSTRAINT fk_step_segment FOREIGN KEY(segment_id,user_id,fragment_id) REFERENCES knowledge_segments(id,user_id,fragment_id) ON DELETE CASCADE,
    CONSTRAINT ck_step_config CHECK(ordinal>=0 AND day_no BETWEEN 1 AND 28 AND estimated_seconds BETWEEN 1 AND 14400
        AND step_kind IN ('LEARN','RECALL','QUIZ','REVIEW')
        AND ((completed=TRUE AND completed_at IS NOT NULL) OR (completed=FALSE AND completed_at IS NULL)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE learning_step_events (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    event_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    step_id BIGINT NOT NULL,
    expected_revision BIGINT NOT NULL,
    completed BOOLEAN NOT NULL,
    applied BOOLEAN NOT NULL,
    received_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_learning_step_event(user_id,event_key),
    CONSTRAINT fk_step_event FOREIGN KEY(step_id,user_id) REFERENCES learning_steps(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_step_event_revision CHECK(expected_revision>=1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
