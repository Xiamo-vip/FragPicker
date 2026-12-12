-- Deliberately no backfill: historical videos require an explicit selection.
CREATE TABLE visual_jobs (
    fragment_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'QUEUED',
    attempts INT NOT NULL DEFAULT 0,
    lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    lease_expires_at DATETIME(3),
    due_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    PRIMARY KEY (fragment_id, user_id),
    KEY ix_visual_due (status, due_at, fragment_id),
    KEY ix_visual_expiry (status, lease_expires_at),
    CONSTRAINT fk_visual_owner FOREIGN KEY (fragment_id, user_id)
        REFERENCES fragments(id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_visual_attempts CHECK (attempts >= 0),
    CONSTRAINT ck_visual_lease CHECK (
        (status = 'RUNNING' AND lease_token IS NOT NULL AND lease_expires_at IS NOT NULL)
        OR (status IN ('QUEUED','READY','PARTIAL','IMAGE_ONLY','FAILED','CANCELLED')
            AND lease_token IS NULL AND lease_expires_at IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE fragment_visual_frames (
    fragment_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    at_ms BIGINT NOT NULL,
    dhash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    bucket VARCHAR(63) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    object_key VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    size_bytes BIGINT NOT NULL,
    ocr_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    ocr_text MEDIUMTEXT,
    ocr_evidence JSON,
    PRIMARY KEY (fragment_id, user_id, at_ms),
    KEY ix_visual_library (user_id, fragment_id, at_ms),
    CONSTRAINT fk_visual_job FOREIGN KEY (fragment_id, user_id)
        REFERENCES visual_jobs(fragment_id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_visual_time CHECK (at_ms >= 0 AND size_bytes > 0),
    CONSTRAINT ck_visual_text CHECK (
        (ocr_status = 'OK' AND ocr_text IS NOT NULL AND CHAR_LENGTH(ocr_text) > 0 AND ocr_evidence IS NOT NULL)
        OR (ocr_status IN ('EMPTY','UNAVAILABLE','FAILED','DISABLED') AND ocr_text IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
