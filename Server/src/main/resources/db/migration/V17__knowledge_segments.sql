CREATE TABLE knowledge_segments (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    start_ms BIGINT NOT NULL,
    end_ms BIGINT NOT NULL,
    note TEXT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_segment_range (user_id, fragment_id, start_ms, end_ms),
    UNIQUE KEY uk_segment_owner (id, user_id),
    KEY ix_saved_segments (user_id, id),
    KEY ix_video_segments (user_id, fragment_id, id),
    CONSTRAINT fk_segment_video FOREIGN KEY (fragment_id, user_id)
        REFERENCES fragments(id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_segment_range CHECK (start_ms >= 0 AND end_ms > start_ms),
    CONSTRAINT ck_segment_note CHECK (CHAR_LENGTH(note) <= 1000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE segment_evidence (
    segment_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    source_kind VARCHAR(24) NOT NULL,
    source_ordinal INT NOT NULL,
    start_ms BIGINT NOT NULL,
    end_ms BIGINT NOT NULL,
    excerpt TEXT NOT NULL,
    PRIMARY KEY (segment_id, source_kind, source_ordinal),
    CONSTRAINT fk_segment_evidence FOREIGN KEY (segment_id, user_id)
        REFERENCES knowledge_segments(id, user_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
