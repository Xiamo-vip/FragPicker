-- User choices outlive index manifests. Original relations continue to hold the source evidence.
-- No historical graph computation or paid service invocation is triggered by this migration.
CREATE TABLE concept_relation_preferences (
    user_id BIGINT NOT NULL,
    source_id BIGINT NOT NULL,
    target_id BIGINT NOT NULL,
    original_kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    hidden BOOLEAN NOT NULL DEFAULT FALSE,
    corrected_kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL,
    reversed BOOLEAN NOT NULL DEFAULT FALSE,
    revision BIGINT NOT NULL DEFAULT 1,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id,source_id,target_id,original_kind),
    KEY ix_relation_pref_target (user_id,target_id),
    CONSTRAINT fk_relation_pref_source FOREIGN KEY (user_id,source_id)
        REFERENCES knowledge_concepts(user_id,id) ON DELETE CASCADE,
    CONSTRAINT fk_relation_pref_target FOREIGN KEY (user_id,target_id)
        REFERENCES knowledge_concepts(user_id,id) ON DELETE CASCADE,
    CONSTRAINT ck_relation_pref_endpoints CHECK (source_id <> target_id AND
        (original_kind NOT IN ('RELATED_TO','CONTRASTS') OR source_id < target_id)),
    CONSTRAINT ck_relation_pref_original CHECK (original_kind IN
        ('RELATED_TO','PREREQUISITE','SUPPORTS','CONTRASTS','EXAMPLE_OF','PART_OF')),
    CONSTRAINT ck_relation_pref_corrected CHECK (corrected_kind IS NULL OR corrected_kind IN
        ('RELATED_TO','PREREQUISITE','SUPPORTS','CONTRASTS','EXAMPLE_OF','PART_OF')),
    CONSTRAINT ck_relation_pref_flags CHECK (hidden IN (0,1) AND reversed IN (0,1) AND revision > 0
        AND (corrected_kind IS NOT NULL OR reversed=0))
) ENGINE=InnoDB;
