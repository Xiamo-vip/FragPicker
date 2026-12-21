-- No retroactive usage/costs and no model calls are created by this migration.
CREATE TABLE model_budgets (
    user_id BIGINT NOT NULL PRIMARY KEY,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    daily_call_limit INT NOT NULL DEFAULT 0,
    daily_cost_limit DECIMAL(24,8) NULL,
    currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pricing_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    blocked BOOLEAN NOT NULL DEFAULT FALSE,
    revision BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    CONSTRAINT fk_model_budget_owner FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT ck_model_budget_limits CHECK(daily_call_limit BETWEEN 0 AND 1000000 AND (daily_cost_limit IS NULL OR daily_cost_limit>=0) AND revision>=0)
) ENGINE=InnoDB;

CREATE TABLE model_usage (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    fragment_id BIGINT NULL,
    request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    purpose VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    model VARCHAR(128) NOT NULL,
    business_date DATE NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'STARTED',
    input_bytes BIGINT NOT NULL,
    input_cap INT NOT NULL,
    output_cap INT NOT NULL,
    input_tokens BIGINT NULL,
    output_tokens BIGINT NULL,
    input_rate DECIMAL(24,8) NULL,
    output_rate DECIMAL(24,8) NULL,
    currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reserved_cost DECIMAL(24,8) NULL,
    estimated_cost DECIMAL(24,8) NULL,
    elapsed_ms BIGINT NULL,
    reason VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at DATETIME(3) NOT NULL,
    completed_at DATETIME(3) NULL,
    UNIQUE KEY uk_model_usage_request(user_id,request_key),
    KEY ix_model_usage_day(user_id,business_date,currency,state),
    KEY ix_model_usage_owner(user_id,id),
    CONSTRAINT fk_model_usage_owner FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT fk_model_usage_source FOREIGN KEY(fragment_id) REFERENCES fragments(id) ON DELETE SET NULL,
    CONSTRAINT ck_model_usage_state CHECK(state IN ('STARTED','REPORTED','UNKNOWN','OVERRUN')),
    CONSTRAINT ck_model_usage_bounds CHECK(input_bytes>=0 AND input_cap>0 AND output_cap>0),
    CONSTRAINT ck_model_usage_tokens CHECK((input_tokens IS NULL OR input_tokens>=0) AND (output_tokens IS NULL OR output_tokens>=0)),
    CONSTRAINT ck_model_usage_price CHECK((input_rate IS NULL OR input_rate>=0) AND (output_rate IS NULL OR output_rate>=0)
        AND (reserved_cost IS NULL OR reserved_cost>=0) AND (estimated_cost IS NULL OR estimated_cost>=0)),
    CONSTRAINT ck_model_usage_rate_pair CHECK((input_rate IS NULL AND output_rate IS NULL AND reserved_cost IS NULL AND estimated_cost IS NULL)
        OR (input_rate IS NOT NULL AND output_rate IS NOT NULL AND reserved_cost IS NOT NULL)),
    CONSTRAINT ck_model_usage_report CHECK(state NOT IN ('REPORTED','OVERRUN') OR (input_tokens IS NOT NULL AND output_tokens IS NOT NULL
        AND (input_rate IS NULL OR estimated_cost IS NOT NULL))),
    CONSTRAINT ck_model_usage_completed CHECK((state='STARTED' AND completed_at IS NULL AND elapsed_ms IS NULL)
        OR (state<>'STARTED' AND completed_at IS NOT NULL AND elapsed_ms IS NOT NULL AND elapsed_ms>=0))
) ENGINE=InnoDB;
