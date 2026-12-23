-- Separate explicit user-control concurrency from rapidly changing frame progress.
ALTER TABLE visual_embedding_backfills ADD COLUMN control_revision BIGINT NOT NULL DEFAULT 1,
    ADD CONSTRAINT ck_frame_control_revision CHECK(control_revision>=1);
