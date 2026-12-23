ALTER TABLE chat_turns ADD COLUMN report_interpretation BOOLEAN NOT NULL DEFAULT FALSE,
 ADD CONSTRAINT ck_chat_report_mode CHECK(report_interpretation IN (FALSE,TRUE));

-- A report may disappear without downgrading its chat to unrestricted ordinary mode.
-- Logical report identity is re-authorized at launch, before provider admission and at completion.
CREATE TABLE report_chat_contexts (
 turn_id BIGINT NOT NULL PRIMARY KEY,
 user_id BIGINT NOT NULL,
 report_id BIGINT NOT NULL,
 report_revision BIGINT NOT NULL,
 period_kind VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 anchor_date DATE NOT NULL,
 facts_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 input_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 pricing_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 intent_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 algorithm_version VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME(3) NOT NULL,
 KEY ix_report_chat_owner(user_id,report_id),
 CONSTRAINT fk_report_chat_turn FOREIGN KEY(turn_id,user_id) REFERENCES chat_turns(id,user_id) ON DELETE CASCADE,
 CONSTRAINT ck_report_chat_context CHECK(report_id>0 AND report_revision>0 AND period_kind IN ('WEEK','MONTH','YEAR')
  AND anchor_date>='1970-01-01' AND anchor_date<'9999-01-01'
  AND facts_fingerprint REGEXP '^[0-9a-f]{64}$' AND input_fingerprint REGEXP '^[0-9a-f]{64}$'
  AND pricing_fingerprint REGEXP '^[0-9a-f]{64}$' AND intent_hash REGEXP '^[0-9a-f]{64}$')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
