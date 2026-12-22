-- Lazy state: existing cards remain due at creation without automatic grading or paid calls.
CREATE TABLE review_states (
    card_id BIGINT NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    card_revision BIGINT NOT NULL,
    algorithm_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scheduler_json JSON NOT NULL,
    card_json JSON NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    step INT NULL,
    stability DOUBLE NOT NULL,
    difficulty DOUBLE NOT NULL,
    due_at DATETIME(3) NOT NULL,
    last_review_at DATETIME(3) NOT NULL,
    review_count INT NOT NULL,
    lapse_count INT NOT NULL,
    revision BIGINT NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    KEY ix_review_due(user_id,due_at,card_id),
    CONSTRAINT fk_review_state FOREIGN KEY(card_id,user_id) REFERENCES review_cards(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_review_state CHECK(state IN ('LEARNING','REVIEW','RELEARNING') AND (step IS NULL OR step>=0)
        AND stability>0 AND difficulty BETWEEN 1 AND 10 AND due_at>last_review_at
        AND card_revision>=1 AND review_count>0 AND lapse_count>=0 AND lapse_count<=review_count AND revision>=1
        AND JSON_TYPE(card_json)='OBJECT' AND JSON_TYPE(scheduler_json)='OBJECT')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE review_events (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    card_id BIGINT NOT NULL,
    card_revision BIGINT NOT NULL,
    rating VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reviewed_at DATETIME(3) NOT NULL,
    client_reviewed_at DATETIME(3) NULL,
    received_at DATETIME(3) NOT NULL,
    algorithm_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scheduler_json JSON NOT NULL,
    card_json JSON NOT NULL,
    sequence_no INT NOT NULL,
    lapse_count INT NOT NULL,
    UNIQUE KEY uk_review_event(user_id,event_id),
    KEY ix_review_replay(user_id,card_id,card_revision,reviewed_at,event_id),
    KEY ix_review_history(user_id,card_id,id),
    CONSTRAINT fk_review_event FOREIGN KEY(card_id,user_id) REFERENCES review_cards(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_review_event CHECK(card_revision>=1 AND rating IN ('AGAIN','HARD','GOOD','EASY')
        AND sequence_no>=1 AND lapse_count>=0 AND lapse_count<=sequence_no
        AND JSON_TYPE(card_json)='OBJECT' AND JSON_TYPE(scheduler_json)='OBJECT')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
