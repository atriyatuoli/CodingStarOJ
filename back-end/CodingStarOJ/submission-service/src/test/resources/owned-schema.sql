-- H2/MySQL compatibility fixture: submission-owned tables only.
CREATE TABLE IF NOT EXISTS oj_submission (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    problem_id BIGINT NOT NULL,
    problem_key VARCHAR(64) NOT NULL,
    language VARCHAR(32) NOT NULL,
    source_code MEDIUMTEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    verdict VARCHAR(64) NOT NULL,
    compile_output MEDIUMTEXT,
    runtime_message MEDIUMTEXT,
    -- NULL means the submission came from the public problem library and belongs to no
    -- contest. Contest attribution is decided at submit time and never recomputed from
    -- the contest window, so overlapping or reconfigured contests cannot steal a row.
    contest_id BIGINT,
    -- IOI partial score, computed and persisted when judging finishes. NULL for ICPC
    -- submissions and for submissions that have not been judged yet.
    score BIGINT,
    score_computed_at DATETIME,
    -- Rejudge fencing: bumped in the same conditional UPDATE that resets a submission to
    -- QUEUED. Judge writes must match the round they were queued with.
    rejudge_round BIGINT NOT NULL DEFAULT 0,
    -- Additive binding only: NULL deliberately preserves the missing basis of legacy results.
    idempotency_key VARCHAR(128),
    evaluation_version VARCHAR(64),
    evaluation_scoring_policy VARCHAR(32),
    evaluation_problem_score INT,
    -- Frozen at submit time: true when a teacher used the trial-run exemption.
    test_submission TINYINT(1) NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL,
    started_at DATETIME,
    finished_at DATETIME
);
CREATE TABLE IF NOT EXISTS oj_submission_admission (
    id BIGINT PRIMARY KEY
);
CREATE TABLE IF NOT EXISTS oj_judge_task (
    id VARCHAR(36) PRIMARY KEY,
    submission_id BIGINT NOT NULL,
    evaluation_round BIGINT NOT NULL,
    state VARCHAR(32) NOT NULL,
    dispatch_attempts INT NOT NULL DEFAULT 0,
    next_dispatch_at DATETIME(6) NOT NULL,
    dispatch_owner VARCHAR(36),
    dispatch_lease_until DATETIME(6),
    published_at DATETIME(6),
    received_at DATETIME(6),
    execution_attempts INT NOT NULL DEFAULT 0,
    fencing_token BIGINT NOT NULL DEFAULT 0,
    attempt_started TINYINT(1) NOT NULL DEFAULT 0,
    cycle_attempts INT NOT NULL DEFAULT 0,
    max_attempts INT NOT NULL DEFAULT 0,
    lease_owner VARCHAR(36) NULL,
    lease_until DATETIME(6) NULL,
    next_execution_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    last_execution_error VARCHAR(64) NULL,
    last_dispatch_error VARCHAR(32),
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
);
CREATE TABLE IF NOT EXISTS oj_submission_case (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    submission_id BIGINT NOT NULL,
    case_index INT NOT NULL,
    status VARCHAR(64) NOT NULL,
    time_ms BIGINT NOT NULL,
    time_us BIGINT NOT NULL DEFAULT -1,
    cpu_time_us BIGINT NOT NULL DEFAULT -1,
    wall_time_us BIGINT NOT NULL DEFAULT -1,
    memory_kb BIGINT NOT NULL,
    raw_memory_kb BIGINT NOT NULL DEFAULT -1,
    memory_baseline_kb BIGINT NOT NULL DEFAULT 0,
    metrics_version VARCHAR(64) NOT NULL DEFAULT 'legacy-wall-rss-v1',
    message TEXT,
    expected_output MEDIUMTEXT,
    actual_output MEDIUMTEXT,
    sample TINYINT(1) NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL
);
CREATE TABLE IF NOT EXISTS oj_judge_execution_audit (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    task_id VARCHAR(36) NOT NULL,
    evaluation_round BIGINT NOT NULL,
    attempt BIGINT NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    actor_id BIGINT,
    request_key VARCHAR(36),
    reason VARCHAR(200),
    next_execution_at DATETIME(6),
    created_at DATETIME(6) NOT NULL
);
CREATE TABLE IF NOT EXISTS oj_submission_result_outbox (
    id VARCHAR(36) PRIMARY KEY,
    schema_version INT NOT NULL,
    task_id VARCHAR(36) NOT NULL,
    submission_id BIGINT NOT NULL,
    evaluation_round BIGINT NOT NULL,
    attempt BIGINT NOT NULL,
    status VARCHAR(64) NOT NULL,
    verdict VARCHAR(64) NOT NULL,
    score INT,
    evaluation_version VARCHAR(64),
    created_at DATETIME(6) NOT NULL,
    published_at DATETIME(6)
);
CREATE TABLE IF NOT EXISTS oj_submission_rejudge_request (
    id VARCHAR(36) PRIMARY KEY,
    request_hash VARCHAR(64) NOT NULL,
    cursor_submission_id BIGINT NOT NULL DEFAULT 0,
    last_submission_id BIGINT,
    superseded TINYINT(1) NOT NULL DEFAULT 0,
    completed_at DATETIME(6),
    created_at DATETIME(6) NOT NULL
);
CREATE TABLE IF NOT EXISTS oj_submission_rejudge_fence (
    contest_id BIGINT NOT NULL,
    problem_id BIGINT NOT NULL,
    change_sequence BIGINT NOT NULL DEFAULT 0,
    request_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (contest_id,problem_id)
);