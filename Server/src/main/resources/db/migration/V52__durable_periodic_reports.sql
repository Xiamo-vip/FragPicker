-- CPU-only, source-redacted report snapshots. No historical learning events or paid model jobs are synthesized.
CREATE TABLE periodic_reports (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 user_id BIGINT NOT NULL,
 period_kind VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 start_date DATE NOT NULL,
 end_date DATE NOT NULL,
 creation_origin VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 format_version VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
 revision BIGINT NOT NULL DEFAULT 1,
 attempts INT NOT NULL DEFAULT 0,
 due_at DATETIME(3) NOT NULL,
 lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 lease_expires_at DATETIME(3) NULL,
 snapshot_json JSON NULL,
 fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 snapshot_revision BIGINT NULL,
 observed_at DATETIME(3) NULL,
 built_at DATETIME(3) NULL,
 next_check_at DATETIME(3) NOT NULL,
 error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 created_at DATETIME(3) NOT NULL,
 updated_at DATETIME(3) NOT NULL,
 UNIQUE KEY uk_report_window(user_id,period_kind,start_date),
 UNIQUE KEY uk_report_owner(id,user_id),
 KEY ix_report_due(state,due_at,id),
 KEY ix_report_lease(state,lease_expires_at,id),
 KEY ix_report_check(state,next_check_at,id),
 KEY ix_report_page(user_id,id),
 CONSTRAINT fk_periodic_report_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
 CONSTRAINT ck_report_window CHECK(period_kind IN ('WEEK','MONTH','YEAR') AND end_date>start_date AND DATEDIFF(end_date,start_date)<=366 AND creation_origin IN ('USER','SCHEDULE')),
 CONSTRAINT ck_report_job CHECK(revision>=1 AND attempts BETWEEN 0 AND 3 AND state IN ('PENDING','RUNNING','SUCCEEDED','FAILED','CANCELLED')
   AND ((state='RUNNING' AND lease_token IS NOT NULL AND lease_expires_at IS NOT NULL) OR (state<>'RUNNING' AND lease_token IS NULL AND lease_expires_at IS NULL))),
 CONSTRAINT ck_report_snapshot CHECK((state='SUCCEEDED' AND snapshot_json IS NOT NULL AND JSON_TYPE(snapshot_json)='OBJECT'
   AND OCTET_LENGTH(CAST(snapshot_json AS CHAR))<=262144 AND fingerprint IS NOT NULL AND snapshot_revision IS NOT NULL AND snapshot_revision=revision AND observed_at IS NOT NULL AND built_at IS NOT NULL AND built_at>=observed_at)
   OR (state<>'SUCCEEDED' AND snapshot_json IS NULL AND fingerprint IS NULL AND snapshot_revision IS NULL AND observed_at IS NULL AND built_at IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE periodic_report_requests (
 user_id BIGINT NOT NULL,
 request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 command_kind VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 report_id BIGINT NOT NULL,
 result_revision BIGINT NOT NULL,
 created_at DATETIME(3) NOT NULL,
 PRIMARY KEY(user_id,request_key),
 CONSTRAINT fk_report_request FOREIGN KEY(report_id,user_id) REFERENCES periodic_reports(id,user_id) ON DELETE CASCADE,
 CONSTRAINT ck_report_request CHECK(command_kind IN ('BUILD','CANCEL') AND result_revision>=1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE periodic_report_accounts (
 user_id BIGINT NOT NULL PRIMARY KEY,
 next_scan_at DATETIME(3) NOT NULL,
 CONSTRAINT fk_report_account FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE periodic_report_schedule (
 user_id BIGINT NOT NULL,
 period_kind VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 next_start_date DATE NOT NULL,
 updated_at DATETIME(3) NOT NULL,
 PRIMARY KEY(user_id,period_kind),
 CONSTRAINT fk_report_schedule FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
 CONSTRAINT ck_report_schedule CHECK(period_kind IN ('WEEK','MONTH','YEAR'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
