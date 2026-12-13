-- Captions are model inferences, not screen text. Existing rows remain unprocessed.
ALTER TABLE fragment_visual_frames
    ADD COLUMN caption_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'NOT_REQUESTED',
    ADD COLUMN caption_model VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN caption_text VARCHAR(512) NULL,
    ADD CONSTRAINT ck_visual_caption CHECK (
        (caption_status='OK' AND caption_model IS NOT NULL AND CHAR_LENGTH(caption_model)>0
            AND caption_text IS NOT NULL AND CHAR_LENGTH(TRIM(caption_text))>0)
        OR (caption_status IN ('NOT_REQUESTED','UNAVAILABLE','FAILED')
            AND caption_model IS NULL AND caption_text IS NULL)
    );
