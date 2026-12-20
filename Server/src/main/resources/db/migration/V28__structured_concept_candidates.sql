-- Optional enrichment output. Existing content is not reprocessed or billed by this migration.
ALTER TABLE fragment_knowledge
    ADD COLUMN concept_candidates JSON NULL,
    ADD CONSTRAINT ck_concept_candidates CHECK (concept_candidates IS NULL OR
        (JSON_TYPE(concept_candidates) = 'ARRAY' AND JSON_LENGTH(concept_candidates) <= 24));
