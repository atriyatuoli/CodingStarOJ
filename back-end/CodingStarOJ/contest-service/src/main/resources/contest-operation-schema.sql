-- Contest-owned operation journal and target/old reference union.
CREATE TABLE IF NOT EXISTS oj_contest_operation (
    id VARCHAR(36) PRIMARY KEY,
    sequence_id BIGINT NOT NULL AUTO_INCREMENT UNIQUE,
    contest_id BIGINT NOT NULL,
    kind VARCHAR(20) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    base_json MEDIUMTEXT NOT NULL,
    target_json MEDIUMTEXT NOT NULL,
    state VARCHAR(20) NOT NULL,
    last_error VARCHAR(64),
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL,
    lease_owner VARCHAR(36),
    lease_until DATETIME(6),
    fencing_token BIGINT NOT NULL DEFAULT 0,
    effective_at DATETIME(6),
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    KEY idx_contest_operation_due (state,next_attempt_at,lease_until),
    KEY idx_contest_operation_latest (contest_id,sequence_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_contest_operation_problem (
    operation_id VARCHAR(36) NOT NULL,
    problem_id BIGINT NOT NULL,
    PRIMARY KEY (operation_id,problem_id),
    KEY idx_contest_operation_problem (problem_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
