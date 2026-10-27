-- Problem-owned intent and independently acknowledged submission scopes.
CREATE TABLE IF NOT EXISTS oj_problem_evaluation_change (
    id VARCHAR(36) PRIMARY KEY,
    sequence_id BIGINT NOT NULL AUTO_INCREMENT UNIQUE,
    problem_id BIGINT NOT NULL,
    kind VARCHAR(32) NOT NULL,
    request_fingerprint VARCHAR(64) NOT NULL,
    reply_json MEDIUMTEXT,
    base_version VARCHAR(64) NOT NULL,
    target_version VARCHAR(64) NOT NULL,
    plan_json LONGTEXT NOT NULL,
    state VARCHAR(20) NOT NULL,
    last_error VARCHAR(64),
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL,
    lease_owner VARCHAR(36),
    lease_until DATETIME(6),
    fencing_token BIGINT NOT NULL DEFAULT 0,
    effective_at DATETIME(6),
    cache_dirty TINYINT(1) NOT NULL DEFAULT 1,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    KEY idx_problem_evaluation_due (state,next_attempt_at,lease_until),
    KEY idx_problem_evaluation_latest (problem_id,sequence_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS oj_problem_evaluation_scope (
    operation_id VARCHAR(36) NOT NULL,
    contest_id BIGINT NOT NULL,
    command_json TEXT NOT NULL,
    prepared TINYINT(1) NOT NULL DEFAULT 0,
    committed TINYINT(1) NOT NULL DEFAULT 0,
    total BIGINT NOT NULL DEFAULT 0,
    completed BIGINT NOT NULL DEFAULT 0,
    superseded BIGINT NOT NULL DEFAULT 0,
    pending BIGINT NOT NULL DEFAULT 0,
    observed_at DATETIME(6),
    PRIMARY KEY (operation_id,contest_id),
    KEY idx_problem_evaluation_scope_contest (contest_id,operation_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
