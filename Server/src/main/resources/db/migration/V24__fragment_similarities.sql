-- Resource identities are non-unique: the user can keep multiple shares.
CREATE INDEX ix_owned_media_digest ON fragment_stored_media (user_id, kind, sha256, fragment_id);

CREATE TABLE fragment_platform_keys (
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    platform VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    resource_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (user_id, fragment_id),
    KEY ix_owned_platform_resource (user_id, platform, resource_key, fragment_id),
    CONSTRAINT fk_platform_key_owner FOREIGN KEY (fragment_id, user_id)
        REFERENCES fragments(id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_platform_key CHECK (CHAR_LENGTH(TRIM(platform)) > 0 AND CHAR_LENGTH(TRIM(resource_key)) > 0)
) ENGINE=InnoDB;

-- One unordered pair per owner. Missing scores mean unavailable evidence, not zero similarity.
CREATE TABLE fragment_similarities (
    user_id BIGINT NOT NULL,
    lower_id BIGINT NOT NULL,
    higher_id BIGINT NOT NULL,
    algorithm_version VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    input_digest BINARY(32) NOT NULL,
    same_file BOOLEAN NOT NULL DEFAULT FALSE,
    same_platform_resource BOOLEAN NOT NULL DEFAULT FALSE,
    frame_score DECIMAL(6,5) NULL,
    transcript_score DECIMAL(6,5) NULL,
    knowledge_score DECIMAL(6,5) NULL,
    evidence JSON NOT NULL,
    analyzed_at DATETIME(3) NOT NULL,
    PRIMARY KEY (user_id, lower_id, higher_id),
    KEY ix_similarity_reverse (user_id, higher_id, lower_id),
    CONSTRAINT fk_similarity_lower FOREIGN KEY (lower_id, user_id)
        REFERENCES fragments(id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_similarity_higher FOREIGN KEY (higher_id, user_id)
        REFERENCES fragments(id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_similarity_order CHECK (lower_id < higher_id),
    CONSTRAINT ck_similarity_version CHECK (CHAR_LENGTH(TRIM(algorithm_version)) > 0),
    CONSTRAINT ck_similarity_flags CHECK (same_file IN (0,1) AND same_platform_resource IN (0,1)),
    CONSTRAINT ck_similarity_frame CHECK (frame_score BETWEEN 0 AND 1),
    CONSTRAINT ck_similarity_text CHECK (transcript_score BETWEEN 0 AND 1),
    CONSTRAINT ck_similarity_knowledge CHECK (knowledge_score BETWEEN 0 AND 1),
    CONSTRAINT ck_similarity_signal CHECK (same_file=1 OR same_platform_resource=1 OR frame_score IS NOT NULL
        OR transcript_score IS NOT NULL OR knowledge_score IS NOT NULL),
    CONSTRAINT ck_similarity_evidence CHECK (JSON_TYPE(evidence)='OBJECT')
) ENGINE=InnoDB;
