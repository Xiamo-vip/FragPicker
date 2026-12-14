-- No backfill: existing videos enter the graph only on explicit upgrade.
CREATE TABLE knowledge_concepts (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    display_name VARCHAR(128) NOT NULL,
    kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'CONCEPT',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_concept_owner (user_id,id),
    CONSTRAINT fk_concept_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT ck_concept_name CHECK (CHAR_LENGTH(TRIM(display_name)) > 0),
    CONSTRAINT ck_concept_kind CHECK (kind IN ('CONCEPT','TERM','PERSON','WORK','EXAMPLE','METHOD','STEP'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Canonical names and aliases share a single per-user namespace.
CREATE TABLE concept_aliases (
    user_id BIGINT NOT NULL,
    name_key VARCHAR(128) COLLATE utf8mb4_bin NOT NULL,
    concept_id BIGINT NOT NULL,
    PRIMARY KEY (user_id,name_key),
    KEY ix_alias_concept (user_id,concept_id),
    CONSTRAINT fk_alias_concept FOREIGN KEY (user_id,concept_id)
        REFERENCES knowledge_concepts(user_id,id) ON DELETE CASCADE,
    CONSTRAINT ck_alias_key CHECK (CHAR_LENGTH(TRIM(name_key)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Anchor to searchable chunks, not V17 bookmarks. No duplicate transcript, notes, or signed media URLs.
-- Both keys are required: an ordinal must exist and its manifest must belong to this user.
CREATE TABLE segment_concepts (
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    chunk_ordinal INT NOT NULL,
    concept_id BIGINT NOT NULL,
    origin VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id,fragment_id,chunk_ordinal,concept_id),
    KEY ix_concept_segments (user_id,concept_id,fragment_id,chunk_ordinal),
    CONSTRAINT fk_concept_node FOREIGN KEY (user_id,concept_id)
        REFERENCES knowledge_concepts(user_id,id) ON DELETE CASCADE,
    CONSTRAINT fk_concept_manifest FOREIGN KEY (fragment_id,user_id)
        REFERENCES fragment_indexes(fragment_id,user_id) ON DELETE CASCADE,
    CONSTRAINT fk_concept_chunk FOREIGN KEY (fragment_id,chunk_ordinal)
        REFERENCES fragment_index_chunks(fragment_id,ordinal) ON DELETE CASCADE,
    CONSTRAINT ck_concept_origin CHECK (origin IN ('KEYWORD','LOCAL','MODEL','USER'))
) ENGINE=InnoDB;

-- Each row represents a directed assertion with one source. Aggregate distinct sources on read.
CREATE TABLE concept_relations (
    user_id BIGINT NOT NULL,
    source_id BIGINT NOT NULL,
    target_id BIGINT NOT NULL,
    relation_kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fragment_id BIGINT NOT NULL,
    chunk_ordinal INT NOT NULL,
    origin VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id,source_id,target_id,relation_kind,fragment_id,chunk_ordinal),
    KEY ix_relation_incoming (user_id,target_id,source_id),
    KEY ix_relation_source (user_id,fragment_id,chunk_ordinal,source_id),
    KEY ix_relation_target (user_id,fragment_id,chunk_ordinal,target_id),
    CONSTRAINT fk_relation_source FOREIGN KEY (user_id,fragment_id,chunk_ordinal,source_id)
        REFERENCES segment_concepts(user_id,fragment_id,chunk_ordinal,concept_id) ON DELETE CASCADE,
    CONSTRAINT fk_relation_target FOREIGN KEY (user_id,fragment_id,chunk_ordinal,target_id)
        REFERENCES segment_concepts(user_id,fragment_id,chunk_ordinal,concept_id) ON DELETE CASCADE,
    CONSTRAINT ck_relation_kind CHECK (relation_kind IN
        ('RELATED_TO','PREREQUISITE','SUPPORTS','CONTRASTS','EXAMPLE_OF','PART_OF')),
    CONSTRAINT ck_relation_origin CHECK (origin IN ('LOCAL','MODEL','USER')),
    CONSTRAINT ck_relation_direction CHECK (source_id <> target_id AND
        (relation_kind NOT IN ('RELATED_TO','CONTRASTS') OR source_id < target_id))
) ENGINE=InnoDB;
