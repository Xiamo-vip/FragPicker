-- Do not infer an intent from fragments.note. Missing row = unclassified, revision 0.
-- Clearing a previously chosen intent retains the revision to fence stale clients.
CREATE TABLE collection_intents (
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NOT NULL,
    kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    custom_label VARCHAR(80) NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (user_id, fragment_id),
    KEY ix_intent_list (user_id, kind, fragment_id),
    CONSTRAINT fk_intent_owner FOREIGN KEY (fragment_id, user_id)
        REFERENCES fragments(id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_intent_kind CHECK (kind IN
        ('USE_LATER','LEARNING','PROJECT','INSPIRATION','PRACTICE','EXAM','WATCH_LATER','CUSTOM','NONE')),
    CONSTRAINT ck_intent_label CHECK (
        (kind='CUSTOM' AND custom_label IS NOT NULL AND CHAR_LENGTH(TRIM(custom_label)) > 0)
        OR (kind<>'CUSTOM' AND custom_label IS NULL)),
    CONSTRAINT ck_intent_revision CHECK (revision > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
