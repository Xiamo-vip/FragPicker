-- Explicit user-created Q&A only. No automatic AI calls, scheduling or historical backfill.
CREATE TABLE review_cards (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    segment_id BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    creation_payload JSON NULL,
    question TEXT NOT NULL,
    answer TEXT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_review_request(user_id,request_id),
    UNIQUE KEY uk_review_owner(id,user_id),
    KEY ix_review_page(user_id,deleted,id),
    KEY ix_review_segment(user_id,segment_id,deleted,id),
    CONSTRAINT fk_review_segment FOREIGN KEY(segment_id,user_id,fragment_id)
        REFERENCES knowledge_segments(id,user_id,fragment_id) ON DELETE CASCADE,
    CONSTRAINT ck_review_revision CHECK(revision>=1),
    CONSTRAINT ck_review_content CHECK(
        (deleted=FALSE AND CHAR_LENGTH(question) BETWEEN 1 AND 500 AND CHAR_LENGTH(answer) BETWEEN 1 AND 2000
            AND creation_payload IS NOT NULL AND JSON_TYPE(creation_payload)='OBJECT')
        OR (deleted=TRUE AND question='' AND answer='' AND creation_payload IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE review_card_evidence (
    card_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    source_kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_ordinal BIGINT NOT NULL,
    start_ms BIGINT NOT NULL,
    end_ms BIGINT NOT NULL,
    excerpt TEXT NOT NULL,
    source_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    truncated BOOLEAN NOT NULL,
    PRIMARY KEY(card_id,source_kind,source_ordinal),
    CONSTRAINT fk_review_evidence FOREIGN KEY(card_id,user_id)
        REFERENCES review_cards(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_review_evidence CHECK(source_kind IN ('TRANSCRIPT','OCR') AND source_ordinal>=0
        AND start_ms>=0 AND end_ms>=start_ms AND (source_kind<>'OCR' OR start_ms=end_ms)
        AND CHAR_LENGTH(excerpt) BETWEEN 1 AND 1000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
