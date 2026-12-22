-- Reviewed draft content is additive; existing manual Q&A cards need no rewrite.
CREATE TABLE review_card_content (
    card_id BIGINT NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    content_json JSON NOT NULL,
    CONSTRAINT fk_review_content FOREIGN KEY(card_id,user_id) REFERENCES review_cards(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_review_content_kind CHECK(kind IN ('QUESTION_ANSWER','MULTIPLE_CHOICE','TRUE_FALSE','CLOZE','IMAGE_QUESTION','CODE_UNDERSTANDING')),
    CONSTRAINT ck_review_content_json CHECK(JSON_TYPE(content_json)='OBJECT')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
