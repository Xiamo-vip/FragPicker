-- No retroactive model calls. Preserve existing saved units and manual notes.
ALTER TABLE knowledge_segments
    ADD COLUMN source_origin VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'USER',
    ADD UNIQUE KEY uk_segment_claim_scope(id,user_id,fragment_id),
    ADD CONSTRAINT ck_segment_origin CHECK(source_origin IN ('USER','AI_CLAIM'));
ALTER TABLE segment_evidence MODIFY COLUMN source_ordinal BIGINT NOT NULL;
ALTER TABLE fragment_knowledge ADD COLUMN claim_extraction_json JSON NULL,
    ADD COLUMN claim_extracted_at DATETIME(3) NULL,
    ADD CONSTRAINT ck_claim_extraction_meta CHECK((claim_extraction_json IS NULL AND claim_extracted_at IS NULL) OR (claim_extraction_json IS NOT NULL AND claim_extracted_at IS NOT NULL AND JSON_TYPE(claim_extraction_json)='OBJECT'));

CREATE TABLE knowledge_claims (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    segment_id BIGINT NOT NULL,
    stable_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fields_json JSON NOT NULL,
    original_json JSON NOT NULL,
    note TEXT NOT NULL,
    source_kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_ordinal BIGINT NOT NULL,
    start_ms BIGINT NOT NULL,
    end_ms BIGINT NOT NULL,
    evidence_quote TEXT NOT NULL,
    evidence_text TEXT NOT NULL,
    source_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    truncated BOOLEAN NOT NULL,
    origin VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    extraction_model VARCHAR(128) NULL,
    extraction_version VARCHAR(32) NOT NULL,
    user_modified BOOLEAN NOT NULL DEFAULT FALSE,
    reviewed BOOLEAN NOT NULL DEFAULT FALSE,
    hidden BOOLEAN NOT NULL DEFAULT FALSE,
    revision BIGINT NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_claim_candidate(user_id,fragment_id,stable_key),
    KEY ix_claim_owner(user_id,id),
    KEY ix_claim_video(user_id,fragment_id,id),
    CONSTRAINT fk_claim_unit FOREIGN KEY(segment_id,user_id,fragment_id) REFERENCES knowledge_segments(id,user_id,fragment_id) ON DELETE CASCADE,
    CONSTRAINT ck_claim_json CHECK(JSON_TYPE(fields_json)='OBJECT' AND JSON_TYPE(original_json)='OBJECT'),
    CONSTRAINT ck_claim_source CHECK(source_kind IN ('TRANSCRIPT','OCR') AND source_ordinal>=0 AND start_ms>=0 AND end_ms>=start_ms AND (source_kind<>'OCR' OR end_ms=start_ms)),
    CONSTRAINT ck_claim_text CHECK(CHAR_LENGTH(evidence_quote) BETWEEN 1 AND 500 AND CHAR_LENGTH(evidence_text) BETWEEN 1 AND 500 AND CHAR_LENGTH(note)<=1000),
    CONSTRAINT ck_claim_origin CHECK((origin='AI' AND extraction_model IS NOT NULL AND CHAR_LENGTH(extraction_model)>0) OR (origin='USER' AND extraction_model IS NULL)),
    CONSTRAINT ck_claim_revision CHECK(revision>=1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- A user-deleted unit must not be resurrected by an in-flight automatic enrichment response.
CREATE TABLE claim_segment_exclusions (
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    start_ms BIGINT NOT NULL,
    end_ms BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY(user_id,fragment_id,start_ms,end_ms),
    CONSTRAINT fk_claim_excluded_video FOREIGN KEY(fragment_id,user_id) REFERENCES fragments(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_claim_excluded_range CHECK(start_ms>=0 AND end_ms>start_ms)
) ENGINE=InnoDB;
