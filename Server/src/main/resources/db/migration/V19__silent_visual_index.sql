-- Only a verified empty transcript sets this marker; do not infer silence from a provider failure.
ALTER TABLE ingestion_jobs ADD COLUMN silent_duration_ms BIGINT NULL,
    ADD CONSTRAINT ck_silent_duration CHECK (silent_duration_ms IS NULL OR silent_duration_ms >= 0);

-- OCR evidence has a point timestamp (start_ms = end_ms), never a synthetic speech interval.
ALTER TABLE fragment_index_chunks DROP CHECK ck_chunk_kind,
    ADD CONSTRAINT ck_chunk_kind_v19 CHECK (source_kind IN
        ('TITLE','AUTHOR','NOTE','SUMMARY','AI_SUMMARY','KEYWORDS','POINTS','TRANSCRIPT','KEY_POINT','OCR')),
    ADD CONSTRAINT ck_ocr_point CHECK (source_kind <> 'OCR' OR
        (start_ms IS NOT NULL AND end_ms IS NOT NULL AND start_ms = end_ms));
