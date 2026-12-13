-- The absence of a row means encoding was not requested. Do not backfill older frames.
CREATE TABLE visual_embeddings (
    fragment_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    at_ms BIGINT NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    model_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin,
    vector_bytes VARBINARY(2048),
    PRIMARY KEY (fragment_id, user_id, at_ms),
    KEY ix_visual_embedding_search (user_id, model_version, fragment_id, at_ms),
    CONSTRAINT fk_embedding_frame FOREIGN KEY (fragment_id, user_id, at_ms)
        REFERENCES fragment_visual_frames(fragment_id, user_id, at_ms) ON DELETE CASCADE,
    CONSTRAINT ck_visual_embedding CHECK (
        (status='OK' AND model_version IS NOT NULL AND CHAR_LENGTH(model_version)>0
            AND vector_bytes IS NOT NULL AND OCTET_LENGTH(vector_bytes)=2048)
        OR (status IN ('FAILED','UNAVAILABLE') AND model_version IS NULL AND vector_bytes IS NULL))
) ENGINE=InnoDB;
