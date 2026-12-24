-- Draft storage is part of an explicitly requested chat answer, never automatic card creation.
CREATE TABLE chat_review_drafts (
    turn_id BIGINT NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    segment_id BIGINT NULL,
    protocol_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    context_json JSON NOT NULL,
    response_json JSON NOT NULL,
    created_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_chat_review_owner(turn_id,user_id),
    KEY ix_chat_review_video(fragment_id,user_id),
    KEY ix_chat_review_segment(segment_id,user_id,fragment_id),
    CONSTRAINT fk_chat_review_turn FOREIGN KEY(turn_id,user_id) REFERENCES chat_turns(id,user_id) ON DELETE CASCADE,
    CONSTRAINT fk_chat_review_video FOREIGN KEY(fragment_id,user_id) REFERENCES fragments(id,user_id) ON DELETE CASCADE,
    CONSTRAINT fk_chat_review_segment FOREIGN KEY(segment_id,user_id,fragment_id) REFERENCES knowledge_segments(id,user_id,fragment_id) ON DELETE CASCADE,
    CONSTRAINT ck_chat_review_json CHECK(JSON_TYPE(context_json)='OBJECT' AND JSON_TYPE(response_json)='OBJECT')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE chat_review_approvals (
    turn_id BIGINT NOT NULL,
    draft_index INT NOT NULL,
    user_id BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    card_id BIGINT NOT NULL,
    payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY(turn_id,draft_index),
    UNIQUE KEY uk_chat_review_request(user_id,request_id),
    CONSTRAINT fk_chat_review_approval FOREIGN KEY(turn_id,user_id) REFERENCES chat_review_drafts(turn_id,user_id) ON DELETE CASCADE,
    CONSTRAINT fk_chat_review_card FOREIGN KEY(card_id,user_id) REFERENCES review_cards(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_chat_review_index CHECK(draft_index BETWEEN 0 AND 4)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
