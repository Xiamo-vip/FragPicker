-- One resumable run per source. A transaction completes at most one comparison.
-- No automatic backfill. A generation fences retries and stale cancellation requests.
CREATE TABLE similarity_discovery (
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    generation BIGINT NOT NULL DEFAULT 1,
    algorithm_version VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    upper_id BIGINT NOT NULL,
    cursor_id BIGINT NOT NULL DEFAULT 0,
    initial_count BIGINT NOT NULL,
    scanned BIGINT NOT NULL DEFAULT 0,
    insufficient BIGINT NOT NULL DEFAULT 0,
    failures INT NOT NULL DEFAULT 0,
    error_code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NULL,
    due_at DATETIME(3) NOT NULL,
    started_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (user_id,fragment_id),
    KEY ix_discovery_due (status,due_at,user_id,fragment_id),
    CONSTRAINT fk_discovery_source FOREIGN KEY (fragment_id,user_id)
        REFERENCES fragments(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_discovery_version CHECK (generation > 0 AND CHAR_LENGTH(TRIM(algorithm_version)) > 0),
    CONSTRAINT ck_discovery_progress CHECK (cursor_id >= 0 AND cursor_id <= upper_id AND initial_count >= 0
        AND scanned >= 0 AND insufficient >= 0 AND insufficient <= scanned),
    CONSTRAINT ck_discovery_status CHECK (status IN ('PENDING','COMPLETE','CANCELLED','FAILED')),
    CONSTRAINT ck_discovery_error CHECK (failures >= 0 AND (status <> 'FAILED' OR error_code IS NOT NULL))
) ENGINE=InnoDB;

-- Store only successful candidate identifiers. Evidence and scores live in V24.
CREATE TABLE similarity_discovery_hits (
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    reference_id BIGINT NOT NULL,
    PRIMARY KEY (user_id,fragment_id,reference_id),
    CONSTRAINT fk_discovery_hit_run FOREIGN KEY (user_id,fragment_id)
        REFERENCES similarity_discovery(user_id,fragment_id) ON DELETE CASCADE,
    CONSTRAINT fk_discovery_hit_reference FOREIGN KEY (reference_id,user_id)
        REFERENCES fragments(id,user_id) ON DELETE CASCADE,
    CONSTRAINT ck_discovery_distinct CHECK (fragment_id <> reference_id)
) ENGINE=InnoDB;
