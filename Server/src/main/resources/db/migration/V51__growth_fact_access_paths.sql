-- Additive reporting access paths only; no synthetic historical events, totals or report text.
CREATE INDEX ix_report_fragment_created ON fragments(user_id,created_at,id);
CREATE INDEX ix_report_submission_created ON submission_requests(user_id,created_at,id);
CREATE INDEX ix_report_review_time ON review_events(user_id,reviewed_at,received_at,id);
CREATE INDEX ix_report_practice_time ON learning_events(user_id,occurred_at,received_at,id);
-- knowledge_segments(user_id,created_at,id) already exists as ix_segment_recap_date in V43.
