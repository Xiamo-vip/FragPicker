-- Explicit export requests only. No historical generation, model calls or media URL capabilities.
CREATE TABLE export_jobs (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 user_id BIGINT NOT NULL,
 request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 selection_json JSON NOT NULL,
 input_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 format VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 version VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
 revision BIGINT NOT NULL DEFAULT 1,
 attempts INT NOT NULL DEFAULT 0,
 due_at DATETIME(3) NOT NULL,
 lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 lease_expires_at DATETIME(3) NULL,
 artifact LONGBLOB NULL,
 size_bytes BIGINT NULL,
 sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 expires_at DATETIME(3) NULL,
 error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 created_at DATETIME(3) NOT NULL,
 updated_at DATETIME(3) NOT NULL,
 UNIQUE KEY uk_export_request(user_id,request_key),
 KEY ix_export_owner(user_id,id),
 KEY ix_export_due(state,due_at,id),
 KEY ix_export_lease(state,lease_expires_at,id),
 KEY ix_export_expiry(state,expires_at,id),
 CONSTRAINT fk_export_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
 CONSTRAINT ck_export_selection CHECK(JSON_TYPE(selection_json)='OBJECT'),
 CONSTRAINT ck_export_state CHECK(state IN ('PENDING','RUNNING','SUCCEEDED','FAILED','CANCELLED','INVALIDATED','EXPIRED') AND revision>=1 AND attempts BETWEEN 0 AND 3),
 CONSTRAINT ck_export_format CHECK(format IN ('JSON','MARKDOWN','OBSIDIAN_ZIP')),
 CONSTRAINT ck_export_lease CHECK((state='RUNNING' AND lease_token IS NOT NULL AND lease_expires_at IS NOT NULL) OR (state<>'RUNNING' AND lease_token IS NULL AND lease_expires_at IS NULL)),
 CONSTRAINT ck_export_artifact CHECK((state='SUCCEEDED' AND artifact IS NOT NULL AND size_bytes>0 AND OCTET_LENGTH(artifact)=size_bytes AND sha256 IS NOT NULL AND expires_at IS NOT NULL) OR (state<>'SUCCEEDED' AND artifact IS NULL AND size_bytes IS NULL AND sha256 IS NULL AND expires_at IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Conservatively erase all cached export bytes for this owner on explicit content deletion.
-- MySQL FK cascade doesn't fire child triggers: the top-level video and user paths are covered separately.
CREATE TRIGGER export_video_delete BEFORE DELETE ON fragments FOR EACH ROW
 UPDATE export_jobs SET state='INVALIDATED',revision=revision+1,artifact=NULL,size_bytes=NULL,sha256=NULL,expires_at=NULL,lease_token=NULL,lease_expires_at=NULL,error_code='EXPORT_SOURCE_DELETED',updated_at=UTC_TIMESTAMP(3) WHERE user_id=OLD.user_id AND state NOT IN ('CANCELLED','INVALIDATED','EXPIRED');
CREATE TRIGGER export_segment_delete BEFORE DELETE ON knowledge_segments FOR EACH ROW
 UPDATE export_jobs SET state='INVALIDATED',revision=revision+1,artifact=NULL,size_bytes=NULL,sha256=NULL,expires_at=NULL,lease_token=NULL,lease_expires_at=NULL,error_code='EXPORT_SOURCE_DELETED',updated_at=UTC_TIMESTAMP(3) WHERE user_id=OLD.user_id AND state NOT IN ('CANCELLED','INVALIDATED','EXPIRED');
CREATE TRIGGER export_concept_delete BEFORE DELETE ON knowledge_concepts FOR EACH ROW
 UPDATE export_jobs SET state='INVALIDATED',revision=revision+1,artifact=NULL,size_bytes=NULL,sha256=NULL,expires_at=NULL,lease_token=NULL,lease_expires_at=NULL,error_code='EXPORT_SOURCE_DELETED',updated_at=UTC_TIMESTAMP(3) WHERE user_id=OLD.user_id AND state NOT IN ('CANCELLED','INVALIDATED','EXPIRED');
CREATE TRIGGER export_card_delete BEFORE UPDATE ON review_cards FOR EACH ROW
 UPDATE export_jobs SET state='INVALIDATED',revision=revision+1,artifact=NULL,size_bytes=NULL,sha256=NULL,expires_at=NULL,lease_token=NULL,lease_expires_at=NULL,error_code='EXPORT_SOURCE_DELETED',updated_at=UTC_TIMESTAMP(3) WHERE user_id=OLD.user_id AND OLD.deleted=FALSE AND NEW.deleted=TRUE AND state NOT IN ('CANCELLED','INVALIDATED','EXPIRED');
CREATE TRIGGER export_topic_delete BEFORE UPDATE ON learning_topics FOR EACH ROW
 UPDATE export_jobs SET state='INVALIDATED',revision=revision+1,artifact=NULL,size_bytes=NULL,sha256=NULL,expires_at=NULL,lease_token=NULL,lease_expires_at=NULL,error_code='EXPORT_SOURCE_DELETED',updated_at=UTC_TIMESTAMP(3) WHERE user_id=OLD.user_id AND OLD.deleted_at IS NULL AND NEW.deleted_at IS NOT NULL AND state NOT IN ('CANCELLED','INVALIDATED','EXPIRED');
