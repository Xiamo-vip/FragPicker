-- User-confirmed topic knowledge snapshots; no automatic generation or paid model work.
CREATE TABLE offline_packages (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 user_id BIGINT NOT NULL,
 topic_id BIGINT NOT NULL,
 request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 selection_json JSON NOT NULL,
 input_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 version VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
 revision BIGINT NOT NULL DEFAULT 1,
 attempts INT NOT NULL DEFAULT 0,
 failures INT NOT NULL DEFAULT 0,
 due_at DATETIME(3) NOT NULL,
 lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 lease_expires_at DATETIME(3) NULL,
 manifest LONGBLOB NULL,
 manifest_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 manifest_bytes INT NULL,
 total_bytes BIGINT NULL,
 resource_count INT NULL,
 expires_at DATETIME(3) NULL,
 error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 created_at DATETIME(3) NOT NULL,
 updated_at DATETIME(3) NOT NULL,
 UNIQUE KEY uk_offline_owner(id,user_id),
 UNIQUE KEY uk_offline_request(user_id,request_key),
 KEY ix_offline_topic(user_id,topic_id,id),
 KEY ix_offline_queue(state,due_at,id),
 KEY ix_offline_expire(state,expires_at),
 CONSTRAINT fk_offline_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
 CONSTRAINT ck_offline_selection CHECK(JSON_TYPE(selection_json)='OBJECT'),
 CONSTRAINT ck_offline_state CHECK(state IN ('PENDING','RUNNING','PAUSED','READY','FAILED','CANCELLED','INVALIDATED','EXPIRED') AND revision>=1 AND attempts BETWEEN 0 AND 1000 AND failures BETWEEN 0 AND 3),
 CONSTRAINT ck_offline_lease CHECK((state='RUNNING' AND lease_token IS NOT NULL AND lease_expires_at IS NOT NULL) OR (state<>'RUNNING' AND lease_token IS NULL AND lease_expires_at IS NULL)),
 CONSTRAINT ck_offline_manifest CHECK((state='READY' AND manifest IS NOT NULL AND manifest_bytes=OCTET_LENGTH(manifest) AND manifest_bytes>0 AND manifest_sha256 IS NOT NULL AND total_bytes>0 AND resource_count BETWEEN 1 AND 4096 AND expires_at IS NOT NULL) OR (state<>'READY' AND manifest IS NULL AND manifest_sha256 IS NULL AND manifest_bytes IS NULL AND total_bytes IS NULL AND resource_count IS NULL AND expires_at IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE offline_package_assets (
 package_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 content_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 size_bytes INT NOT NULL,
 body LONGBLOB NOT NULL,
 PRIMARY KEY(package_id,sha256),
 KEY ix_offline_asset_owner(user_id,package_id),
 CONSTRAINT fk_offline_asset FOREIGN KEY(package_id,user_id) REFERENCES offline_packages(id,user_id) ON DELETE CASCADE,
 CONSTRAINT ck_offline_asset CHECK(size_bytes BETWEEN 1 AND 16777216 AND size_bytes=OCTET_LENGTH(body) AND ((kind='DOCUMENT' AND content_type='application/json') OR (kind='FRAME' AND content_type='image/jpeg' AND size_bytes<=3145728)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE offline_sync_heads (
 user_id BIGINT NOT NULL PRIMARY KEY,
 last_sequence BIGINT NOT NULL,
 CONSTRAINT fk_offline_head FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
 CONSTRAINT ck_offline_head CHECK(last_sequence>=1)
) ENGINE=InnoDB;
CREATE TABLE sync_changes (
 user_id BIGINT NOT NULL,
 sequence_no BIGINT NOT NULL,
 entity_kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 entity_id BIGINT NOT NULL,
 topic_id BIGINT NOT NULL,
 revision BIGINT NOT NULL,
 state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 changed_at DATETIME(3) NOT NULL,
 PRIMARY KEY(user_id,sequence_no),
 CONSTRAINT fk_sync_change_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;

DELIMITER $$
CREATE TRIGGER offline_package_insert AFTER INSERT ON offline_packages FOR EACH ROW
BEGIN
 INSERT INTO offline_sync_heads(user_id,last_sequence) VALUES(NEW.user_id,1) ON DUPLICATE KEY UPDATE last_sequence=last_sequence+1;
 INSERT INTO sync_changes SELECT NEW.user_id,last_sequence,'OFFLINE_PACKAGE',NEW.id,NEW.topic_id,NEW.revision,NEW.state,NEW.updated_at FROM offline_sync_heads WHERE user_id=NEW.user_id;
END$$
CREATE TRIGGER offline_package_update AFTER UPDATE ON offline_packages FOR EACH ROW
BEGIN
 IF NEW.revision<>OLD.revision THEN
  INSERT INTO offline_sync_heads(user_id,last_sequence) VALUES(NEW.user_id,1) ON DUPLICATE KEY UPDATE last_sequence=last_sequence+1;
  INSERT INTO sync_changes SELECT NEW.user_id,last_sequence,'OFFLINE_PACKAGE',NEW.id,NEW.topic_id,NEW.revision,NEW.state,NEW.updated_at FROM offline_sync_heads WHERE user_id=NEW.user_id;
 END IF;
END$$
CREATE PROCEDURE fp_offline_invalidate(IN owned BIGINT,IN topic BIGINT,IN video BIGINT)
BEGIN
 UPDATE offline_packages p SET state='INVALIDATED',revision=revision+1,manifest=NULL,manifest_sha256=NULL,manifest_bytes=NULL,total_bytes=NULL,resource_count=NULL,expires_at=NULL,lease_token=NULL,lease_expires_at=NULL,error_code='OFFLINE_SOURCE_CHANGED',updated_at=UTC_TIMESTAMP(3)
 WHERE p.user_id=owned AND p.state IN ('PENDING','RUNNING','PAUSED','READY','CANCELLED','EXPIRED')
 AND ((topic IS NULL AND video IS NULL) OR p.topic_id=topic OR (topic IS NOT NULL AND EXISTS(SELECT 1 FROM learning_topic_fragments selected JOIN learning_topic_fragments changed ON changed.user_id=selected.user_id AND changed.fragment_id=selected.fragment_id WHERE selected.user_id=owned AND selected.topic_id=p.topic_id AND changed.topic_id=topic)) OR (video IS NOT NULL AND EXISTS(SELECT 1 FROM learning_topic_fragments m WHERE m.user_id=owned AND m.topic_id=p.topic_id AND m.fragment_id=video)));
 DELETE a FROM offline_package_assets a JOIN offline_packages p ON p.id=a.package_id AND p.user_id=a.user_id
 WHERE p.user_id=owned AND p.state='INVALIDATED'
 AND ((topic IS NULL AND video IS NULL) OR p.topic_id=topic OR (topic IS NOT NULL AND EXISTS(SELECT 1 FROM learning_topic_fragments selected JOIN learning_topic_fragments changed ON changed.user_id=selected.user_id AND changed.fragment_id=selected.fragment_id WHERE selected.user_id=owned AND selected.topic_id=p.topic_id AND changed.topic_id=topic)) OR (video IS NOT NULL AND EXISTS(SELECT 1 FROM learning_topic_fragments m WHERE m.user_id=owned AND m.topic_id=p.topic_id AND m.fragment_id=video)));
END$$
CREATE TRIGGER offline_fragments_ai AFTER INSERT ON fragments FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.id);
END$$
CREATE TRIGGER offline_fragments_au AFTER UPDATE ON fragments FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.id);
END$$
CREATE TRIGGER offline_fragments_bd BEFORE DELETE ON fragments FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.id);
END$$
CREATE TRIGGER offline_fragment_video_metadata_ai AFTER INSERT ON fragment_video_metadata FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_video_metadata_au AFTER UPDATE ON fragment_video_metadata FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_video_metadata_bd BEFORE DELETE ON fragment_video_metadata FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
END$$
CREATE TRIGGER offline_fragment_knowledge_ai AFTER INSERT ON fragment_knowledge FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_knowledge_au AFTER UPDATE ON fragment_knowledge FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_knowledge_bd BEFORE DELETE ON fragment_knowledge FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
END$$
CREATE TRIGGER offline_fragment_sentences_ai AFTER INSERT ON fragment_sentences FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_sentences_au AFTER UPDATE ON fragment_sentences FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_sentences_bd BEFORE DELETE ON fragment_sentences FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
END$$
CREATE TRIGGER offline_knowledge_segments_ai AFTER INSERT ON knowledge_segments FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_knowledge_segments_au AFTER UPDATE ON knowledge_segments FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_knowledge_segments_bd BEFORE DELETE ON knowledge_segments FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
END$$
CREATE TRIGGER offline_fragment_visual_frames_ai AFTER INSERT ON fragment_visual_frames FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_visual_frames_au AFTER UPDATE ON fragment_visual_frames FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_visual_frames_bd BEFORE DELETE ON fragment_visual_frames FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
END$$
CREATE TRIGGER offline_fragment_stored_media_ai AFTER INSERT ON fragment_stored_media FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_stored_media_au AFTER UPDATE ON fragment_stored_media FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_stored_media_bd BEFORE DELETE ON fragment_stored_media FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
END$$
CREATE TRIGGER offline_collection_intents_ai AFTER INSERT ON collection_intents FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_collection_intents_au AFTER UPDATE ON collection_intents FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_collection_intents_bd BEFORE DELETE ON collection_intents FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
END$$
CREATE TRIGGER offline_review_cards_ai AFTER INSERT ON review_cards FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_review_cards_au AFTER UPDATE ON review_cards FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_review_cards_bd BEFORE DELETE ON review_cards FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
END$$
CREATE TRIGGER offline_fragment_indexes_ai AFTER INSERT ON fragment_indexes FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_indexes_au AFTER UPDATE ON fragment_indexes FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_indexes_bd BEFORE DELETE ON fragment_indexes FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
END$$
CREATE TRIGGER offline_fragment_index_chunks_ai AFTER INSERT ON fragment_index_chunks FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_index_chunks_au AFTER UPDATE ON fragment_index_chunks FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_fragment_index_chunks_bd BEFORE DELETE ON fragment_index_chunks FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
END$$
CREATE TRIGGER offline_segment_concepts_ai AFTER INSERT ON segment_concepts FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_segment_concepts_au AFTER UPDATE ON segment_concepts FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_segment_concepts_bd BEFORE DELETE ON segment_concepts FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
END$$
CREATE TRIGGER offline_concept_relations_ai AFTER INSERT ON concept_relations FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_concept_relations_au AFTER UPDATE ON concept_relations FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NEW.fragment_id);
END$$
CREATE TRIGGER offline_concept_relations_bd BEFORE DELETE ON concept_relations FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,OLD.fragment_id);
END$$
CREATE TRIGGER offline_knowledge_concepts_ai AFTER INSERT ON knowledge_concepts FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NULL);
END$$
CREATE TRIGGER offline_knowledge_concepts_au AFTER UPDATE ON knowledge_concepts FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,NULL);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NULL);
END$$
CREATE TRIGGER offline_knowledge_concepts_bd BEFORE DELETE ON knowledge_concepts FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,NULL);
END$$
CREATE TRIGGER offline_concept_relation_preferences_ai AFTER INSERT ON concept_relation_preferences FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,NULL);
END$$
CREATE TRIGGER offline_concept_relation_preferences_au AFTER UPDATE ON concept_relation_preferences FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,NULL);
 CALL fp_offline_invalidate(NEW.user_id,NULL,NULL);
END$$
CREATE TRIGGER offline_concept_relation_preferences_bd BEFORE DELETE ON concept_relation_preferences FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,NULL);
END$$
CREATE TRIGGER offline_segment_evidence_ai AFTER INSERT ON segment_evidence FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,(SELECT fragment_id FROM knowledge_segments WHERE user_id=NEW.user_id AND id=NEW.segment_id));
END$$
CREATE TRIGGER offline_segment_evidence_au AFTER UPDATE ON segment_evidence FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,(SELECT fragment_id FROM knowledge_segments WHERE user_id=OLD.user_id AND id=OLD.segment_id));
 CALL fp_offline_invalidate(NEW.user_id,NULL,(SELECT fragment_id FROM knowledge_segments WHERE user_id=NEW.user_id AND id=NEW.segment_id));
END$$
CREATE TRIGGER offline_segment_evidence_bd BEFORE DELETE ON segment_evidence FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,(SELECT fragment_id FROM knowledge_segments WHERE user_id=OLD.user_id AND id=OLD.segment_id));
END$$
CREATE TRIGGER offline_review_card_content_ai AFTER INSERT ON review_card_content FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NULL,(SELECT fragment_id FROM review_cards WHERE user_id=NEW.user_id AND id=NEW.card_id));
END$$
CREATE TRIGGER offline_review_card_content_au AFTER UPDATE ON review_card_content FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,(SELECT fragment_id FROM review_cards WHERE user_id=OLD.user_id AND id=OLD.card_id));
 CALL fp_offline_invalidate(NEW.user_id,NULL,(SELECT fragment_id FROM review_cards WHERE user_id=NEW.user_id AND id=NEW.card_id));
END$$
CREATE TRIGGER offline_review_card_content_bd BEFORE DELETE ON review_card_content FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,NULL,(SELECT fragment_id FROM review_cards WHERE user_id=OLD.user_id AND id=OLD.card_id));
END$$
CREATE TRIGGER offline_learning_topics_ai AFTER INSERT ON learning_topics FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NEW.id,NULL);
END$$
CREATE TRIGGER offline_learning_topics_au AFTER UPDATE ON learning_topics FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,OLD.id,NULL);
 CALL fp_offline_invalidate(NEW.user_id,NEW.id,NULL);
END$$
CREATE TRIGGER offline_learning_topics_bd BEFORE DELETE ON learning_topics FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,OLD.id,NULL);
END$$
CREATE TRIGGER offline_learning_topic_fragments_ai AFTER INSERT ON learning_topic_fragments FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(NEW.user_id,NEW.topic_id,NEW.fragment_id);
END$$
CREATE TRIGGER offline_learning_topic_fragments_au AFTER UPDATE ON learning_topic_fragments FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,OLD.topic_id,OLD.fragment_id);
 CALL fp_offline_invalidate(NEW.user_id,NEW.topic_id,NEW.fragment_id);
END$$
CREATE TRIGGER offline_learning_topic_fragments_bd BEFORE DELETE ON learning_topic_fragments FOR EACH ROW
BEGIN
 CALL fp_offline_invalidate(OLD.user_id,OLD.topic_id,OLD.fragment_id);
END$$
DELIMITER ;
