-- Existing manual actions/events remain unchanged. Local candidates are created only after explicit approval.
ALTER TABLE action_items
    ADD COLUMN suggestion_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN suggestion_index INT NULL,
    ADD COLUMN suggestion_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    DROP CHECK ck_action_state,
    ADD CONSTRAINT ck_action_state CHECK(revision>=1 AND origin IN ('USER_CREATED','USER_REVIEWED_LOCAL')
        AND status IN ('OPEN','COMPLETED')
        AND ((status='OPEN' AND completed_at IS NULL) OR (status='COMPLETED' AND completed_at IS NOT NULL AND CHAR_LENGTH(TRIM(result_note))>0))),
    ADD CONSTRAINT ck_action_suggestion CHECK(
        (deleted_at IS NOT NULL AND suggestion_version IS NULL AND suggestion_index IS NULL AND suggestion_fingerprint IS NULL)
        OR (deleted_at IS NULL AND (
            (origin='USER_CREATED' AND suggestion_version IS NULL AND suggestion_index IS NULL AND suggestion_fingerprint IS NULL)
            OR (origin='USER_REVIEWED_LOCAL' AND suggestion_version IS NOT NULL AND CHAR_LENGTH(suggestion_version) BETWEEN 1 AND 64
                AND suggestion_index IS NOT NULL AND suggestion_index BETWEEN 0 AND 4 AND suggestion_fingerprint IS NOT NULL)
        )));
