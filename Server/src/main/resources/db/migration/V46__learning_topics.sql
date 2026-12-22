-- Manual topics share live videos/segments; no model, backfill or learning event is created.
CREATE TABLE learning_topics (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(80) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL,
    description VARCHAR(2000) NOT NULL,
    active_name VARCHAR(80) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs
        GENERATED ALWAYS AS (IF(deleted_at IS NULL,name,NULL)) VIRTUAL,
    revision BIGINT NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    deleted_at DATETIME(3) NULL,
    UNIQUE KEY uk_topic_owner(id,user_id),
    UNIQUE KEY uk_topic_request(user_id,request_key),
    UNIQUE KEY uk_topic_name(user_id,active_name),
    KEY ix_topic_page(user_id,deleted_at,id),
    CONSTRAINT fk_topic_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT ck_topic_content CHECK(revision>=1 AND CHAR_LENGTH(description)<=2000
        AND ((deleted_at IS NULL AND CHAR_LENGTH(name) BETWEEN 1 AND 80)
            OR (deleted_at IS NOT NULL AND name='' AND description='')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE learning_topic_fragments (
    topic_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    joined_at DATETIME(3) NOT NULL,
    PRIMARY KEY(topic_id,fragment_id),
    KEY ix_topic_fragment_owner(user_id,fragment_id,topic_id),
    CONSTRAINT fk_topic_member_topic FOREIGN KEY(topic_id,user_id)
        REFERENCES learning_topics(id,user_id) ON DELETE CASCADE,
    CONSTRAINT fk_topic_member_video FOREIGN KEY(fragment_id,user_id)
        REFERENCES fragments(id,user_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
