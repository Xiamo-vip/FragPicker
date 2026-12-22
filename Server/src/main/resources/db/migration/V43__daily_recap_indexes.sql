-- Read-only recap queries; no historical card/event rewrites or model jobs.
CREATE INDEX ix_review_recap_date ON review_events(user_id,reviewed_at,card_id,card_revision,rating);
CREATE INDEX ix_segment_recap_date ON knowledge_segments(user_id,created_at,id);
