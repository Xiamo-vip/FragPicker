-- Explicit opt-in only; no historical model calls or generated relations in migration.
ALTER TABLE knowledge_claims ADD UNIQUE KEY uk_claim_relation_scope(id,user_id);
ALTER TABLE fragment_knowledge ADD COLUMN claim_comparison_json JSON NULL,
    ADD COLUMN claim_compared_at DATETIME(3) NULL,
    ADD CONSTRAINT ck_claim_comparison_meta CHECK((claim_comparison_json IS NULL AND claim_compared_at IS NULL)
        OR (claim_comparison_json IS NOT NULL AND claim_compared_at IS NOT NULL AND JSON_TYPE(claim_comparison_json)='OBJECT'));
CREATE TABLE claim_relations (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    claim_a BIGINT NOT NULL,
    claim_b BIGINT NOT NULL,
    basis_a JSON NOT NULL,
    basis_b JSON NOT NULL,
    kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    explanation TEXT NOT NULL,
    original_kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    original_explanation TEXT NOT NULL,
    model VARCHAR(128) NOT NULL,
    algorithm_version VARCHAR(32) NOT NULL,
    user_modified BOOLEAN NOT NULL DEFAULT FALSE,
    reviewed BOOLEAN NOT NULL DEFAULT FALSE,
    hidden BOOLEAN NOT NULL DEFAULT FALSE,
    revision BIGINT NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_claim_relation_pair(user_id,claim_a,claim_b),
    KEY ix_claim_relation_owner(user_id,id),
    CONSTRAINT fk_claim_relation_a FOREIGN KEY(claim_a,user_id) REFERENCES knowledge_claims(id,user_id) ON DELETE CASCADE,
    CONSTRAINT fk_claim_relation_b FOREIGN KEY(claim_b,user_id) REFERENCES knowledge_claims(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_claim_relation_basis CHECK(JSON_TYPE(basis_a)='OBJECT' AND JSON_TYPE(basis_b)='OBJECT'),
    CONSTRAINT ck_claim_relation_kind CHECK(kind IN ('AGREEMENT','COMPLEMENTARY','APPARENT_CONFLICT','DIRECT_CONFLICT','INSUFFICIENT')
        AND original_kind IN ('AGREEMENT','COMPLEMENTARY','APPARENT_CONFLICT','DIRECT_CONFLICT','INSUFFICIENT')),
    CONSTRAINT ck_claim_relation_text CHECK(CHAR_LENGTH(explanation) BETWEEN 1 AND 600 AND CHAR_LENGTH(original_explanation) BETWEEN 1 AND 600
        AND CHAR_LENGTH(model) BETWEEN 1 AND 128 AND revision>=1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
