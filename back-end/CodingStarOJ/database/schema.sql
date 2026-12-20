CREATE TABLE IF NOT EXISTS oj_user (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    username VARCHAR(64) NOT NULL UNIQUE,
    nickname VARCHAR(64) NOT NULL,
    password_hash VARCHAR(255),
    role VARCHAR(32) NOT NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_problem (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    evaluation_change_sequence BIGINT NOT NULL DEFAULT 0,
    problem_key VARCHAR(64) NOT NULL UNIQUE,
    difficulty VARCHAR(16) NOT NULL DEFAULT 'UNSET',
    statement_format VARCHAR(16) NOT NULL DEFAULT 'PLAIN',
    statement_content MEDIUMTEXT,
    title VARCHAR(255) NOT NULL,
    description MEDIUMTEXT NOT NULL,
    input_description MEDIUMTEXT NOT NULL,
    output_description MEDIUMTEXT NOT NULL,
    sample_input MEDIUMTEXT NOT NULL,
    sample_output MEDIUMTEXT NOT NULL,
    constraints_text MEDIUMTEXT NOT NULL,
    time_limit_ms BIGINT NOT NULL,
    memory_limit_mb BIGINT NOT NULL,
    supported_languages VARCHAR(255) NOT NULL,
    archived TINYINT(1) NOT NULL DEFAULT 0,
    publication_status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    next_case_index INT NOT NULL DEFAULT 1,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    KEY idx_problem_archived (archived, created_at),
    KEY idx_problem_publication (publication_status, archived, created_at),
    CONSTRAINT chk_oj_problem_publication_status CHECK (publication_status IN ('DRAFT', 'PUBLISHED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_knowledge_tag (
    code VARCHAR(64) PRIMARY KEY,
    category VARCHAR(32) NOT NULL,
    display_name VARCHAR(64) NOT NULL,
    active TINYINT(1) NOT NULL DEFAULT 1,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    KEY idx_knowledge_tag_category_active (category, active, display_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_problem_tag (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    problem_id BIGINT NOT NULL,
    tag_code VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL,
    UNIQUE KEY uk_problem_tag (problem_id, tag_code),
    KEY idx_problem_tag_problem (problem_id),
    KEY idx_problem_tag_code_problem (tag_code, problem_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_problem_favorite (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    problem_id BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    UNIQUE KEY uk_problem_favorite (user_id, problem_id),
    KEY idx_problem_favorite_user_created (user_id, created_at),
    KEY idx_problem_favorite_problem (problem_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS oj_problem_solution (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    problem_id BIGINT NOT NULL,
    language VARCHAR(32) NOT NULL,
    source_code MEDIUMTEXT NOT NULL,
    version INT NOT NULL DEFAULT 1,
    active TINYINT(1) NOT NULL DEFAULT 1,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    UNIQUE KEY uk_problem_solution_version (problem_id, language, version),
    KEY idx_problem_solution_active (problem_id, active)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_test_case (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    problem_id BIGINT NOT NULL,
    case_index INT NOT NULL,
    input_data MEDIUMTEXT NOT NULL,
    expected_output MEDIUMTEXT NOT NULL,
    sample TINYINT(1) NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL,
    UNIQUE KEY uk_problem_case (problem_id, case_index)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_ai_problem_generation (
    id VARCHAR(64) PRIMARY KEY,
    user_id BIGINT NOT NULL,
    status VARCHAR(32) NOT NULL,
    stage VARCHAR(32) NOT NULL,
    topic_hint TEXT NOT NULL,
    difficulty VARCHAR(16) NOT NULL,
    target_languages VARCHAR(128) NOT NULL,
    tag_codes TEXT NULL,
    requested_test_count INT NOT NULL,
    additional_requirements TEXT,
    seed_value BIGINT,
    idempotency_key VARCHAR(128),
    request_hash VARCHAR(64) NOT NULL,
    package_json MEDIUMTEXT,
    validation_report MEDIUMTEXT,
    candidate_version VARCHAR(64),
    problem_key VARCHAR(64),
    problem_id BIGINT,
    publication_idempotency_key VARCHAR(128),
    published_by BIGINT,
    published_at DATETIME,
    error_message TEXT,
    created_at DATETIME NOT NULL,
    started_at DATETIME,
    finished_at DATETIME,
    lease_owner VARCHAR(128),
    lease_until DATETIME(6),
    fencing_token BIGINT NOT NULL DEFAULT 0,
    KEY idx_ai_problem_generation_user_created (user_id, created_at),
    KEY idx_ai_problem_generation_status (status, created_at),
    KEY idx_ai_problem_generation_claim (status, lease_until, created_at, id),
    UNIQUE KEY uk_ai_problem_generation_user_idempotency (user_id, idempotency_key)
 ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Worker ownership fields for the whole-problem generation queue.  These
-- migrations are idempotent so an existing installation can be upgraded by
-- the same startup script without hiding a duplicate-column error.
SET @ddl_ai_problem_generation_lease_owner = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_problem_generation'
       AND column_name = 'lease_owner') = 0,
    'ALTER TABLE oj_ai_problem_generation ADD COLUMN lease_owner VARCHAR(128) NULL',
    'SELECT 1'
);
PREPARE stmt_ai_problem_generation_lease_owner FROM @ddl_ai_problem_generation_lease_owner;
EXECUTE stmt_ai_problem_generation_lease_owner;
DEALLOCATE PREPARE stmt_ai_problem_generation_lease_owner;

SET @ddl_ai_problem_generation_lease_until = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_problem_generation'
       AND column_name = 'lease_until') = 0,
    'ALTER TABLE oj_ai_problem_generation ADD COLUMN lease_until DATETIME(6) NULL',
    'SELECT 1'
);
PREPARE stmt_ai_problem_generation_lease_until FROM @ddl_ai_problem_generation_lease_until;
EXECUTE stmt_ai_problem_generation_lease_until;
DEALLOCATE PREPARE stmt_ai_problem_generation_lease_until;

SET @ddl_ai_problem_generation_fencing_token = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_problem_generation'
       AND column_name = 'fencing_token') = 0,
    'ALTER TABLE oj_ai_problem_generation ADD COLUMN fencing_token BIGINT NOT NULL DEFAULT 0',
    'SELECT 1'
);
PREPARE stmt_ai_problem_generation_fencing_token FROM @ddl_ai_problem_generation_fencing_token;
EXECUTE stmt_ai_problem_generation_fencing_token;
DEALLOCATE PREPARE stmt_ai_problem_generation_fencing_token;

SET @create_ai_problem_generation_claim_index = (
    SELECT IF(
        COUNT(*) = 0,
        'CREATE INDEX idx_ai_problem_generation_claim ON oj_ai_problem_generation (status, lease_until, created_at, id)',
        'SELECT 1'
    )
    FROM information_schema.statistics
    WHERE table_schema = DATABASE()
      AND table_name = 'oj_ai_problem_generation'
      AND index_name = 'idx_ai_problem_generation_claim'
);
PREPARE create_ai_problem_generation_claim_index_statement FROM @create_ai_problem_generation_claim_index;
EXECUTE create_ai_problem_generation_claim_index_statement;
DEALLOCATE PREPARE create_ai_problem_generation_claim_index_statement;

CREATE TABLE IF NOT EXISTS oj_ai_test_generation (
    id VARCHAR(64) PRIMARY KEY,
    problem_id BIGINT NOT NULL,
    problem_key VARCHAR(64) NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(32) NOT NULL,
    requested_count INT NOT NULL,
    generated_count INT NOT NULL DEFAULT 0,
    valid_count INT NOT NULL DEFAULT 0,
    strategy VARCHAR(32) NOT NULL,
    categories VARCHAR(512) NOT NULL,
    avoid_existing_cases TINYINT(1) NOT NULL DEFAULT 1,
    seed_value BIGINT,
    additional_requirements TEXT,
    idempotency_key VARCHAR(128),
    request_hash VARCHAR(64) NOT NULL,
    problem_version_hash VARCHAR(64) NOT NULL,
    input_spec TEXT,
    stage VARCHAR(32),
    warnings TEXT,
    error_message TEXT,
    created_at DATETIME NOT NULL,
    started_at DATETIME,
    finished_at DATETIME,
    KEY idx_ai_generation_problem_created (problem_id, created_at),
    KEY idx_ai_generation_user_created (user_id, created_at),
    KEY idx_ai_generation_user_status_problem (user_id, status, problem_id),
    UNIQUE KEY uk_ai_generation_user_idempotency (user_id, idempotency_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Both admission counts filter by user and active status; the per-problem count also binds problem_id.
SET @ddl_ai_generation_admission = IF(
    (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE()
        AND table_name = 'oj_ai_test_generation' AND index_name = 'idx_ai_generation_user_status_problem') = 0,
    'CREATE INDEX idx_ai_generation_user_status_problem ON oj_ai_test_generation (user_id, status, problem_id)',
    'SELECT 1');
PREPARE stmt_ai_generation_admission FROM @ddl_ai_generation_admission;
EXECUTE stmt_ai_generation_admission;
DEALLOCATE PREPARE stmt_ai_generation_admission;

CREATE TABLE IF NOT EXISTS oj_ai_test_input_candidate (
    id VARCHAR(64) PRIMARY KEY,
    generation_id VARCHAR(64) NOT NULL,
    candidate_index INT NOT NULL,
    category VARCHAR(32) NOT NULL,
    input_data MEDIUMTEXT NOT NULL,
    explanation TEXT NOT NULL,
    covered_risks TEXT NOT NULL,
    validation_status VARCHAR(32) NOT NULL,
    warnings TEXT,
    expected_output MEDIUMTEXT,
    validation_detail TEXT,
    solution_agreement VARCHAR(32),
    oracle_fingerprint VARCHAR(64),
    discrimination_score INT,
    saved TINYINT(1) NOT NULL DEFAULT 0,
    promoted TINYINT(1) NOT NULL DEFAULT 0,
    promoted_case_index INT,
    reviewed_by BIGINT,
    created_at DATETIME NOT NULL,
    saved_at DATETIME,
    reviewed_at DATETIME,
    promoted_at DATETIME,
    UNIQUE KEY uk_ai_candidate_generation_index (generation_id, candidate_index),
    KEY idx_ai_candidate_generation (generation_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_ai_generation_call (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    generation_id VARCHAR(64) NOT NULL,
    stage VARCHAR(32) NOT NULL,
    prompt MEDIUMTEXT,
    raw_response MEDIUMTEXT,
    prompt_tokens INT,
    completion_tokens INT,
    duration_ms BIGINT,
    created_at DATETIME NOT NULL,
    KEY idx_ai_generation_call_generation (generation_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Problem-owned immutable snapshots. The SHA-256 version addresses the exact UTF-8 payload;
-- use text rather than MySQL JSON, which may reorder fields and change the stored bytes.
CREATE TABLE IF NOT EXISTS oj_problem_evaluation (
    evaluation_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    problem_id BIGINT NOT NULL,
    data_json LONGTEXT NOT NULL,
    created_at DATETIME NOT NULL,
    KEY idx_problem_evaluation (problem_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- A snapshot combines many individually valid test points; it must exceed MEDIUMTEXT capacity.
SET @ddl_problem_evaluation_data = IF(
  (SELECT data_type FROM information_schema.columns
   WHERE table_schema = DATABASE() AND table_name = 'oj_problem_evaluation'
     AND column_name = 'data_json') <> 'longtext',
  'ALTER TABLE oj_problem_evaluation MODIFY COLUMN data_json LONGTEXT NOT NULL',
  'SELECT 1');
PREPARE stmt_problem_evaluation_data FROM @ddl_problem_evaluation_data;
EXECUTE stmt_problem_evaluation_data;
DEALLOCATE PREPARE stmt_problem_evaluation_data;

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
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin,
    evaluation_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    evaluation_scoring_policy VARCHAR(32),
    evaluation_problem_score INT,
    -- Frozen at submit time: true when a teacher used the trial-run exemption.
    test_submission TINYINT(1) NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL,
    started_at DATETIME,
    finished_at DATETIME,
    KEY idx_user_created (user_id, created_at),
    KEY idx_submission_contest (contest_id, created_at, id),
    KEY idx_created (created_at),
    KEY idx_problem_created (problem_id, created_at),
    KEY idx_submission_user_problem_verdict (user_id, problem_id, status, verdict),
    KEY idx_submission_contest_user (contest_id, user_id),
    KEY idx_submission_contest_problem (contest_id, problem_id),
    KEY idx_submission_status_user (status, user_id),
    UNIQUE KEY uk_submission_user_idempotency (user_id, idempotency_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Submission-owned serial admission guard, never an identity/user-domain row lock.
CREATE TABLE IF NOT EXISTS oj_submission_admission (
    id BIGINT PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO oj_submission_admission (id) VALUES (1);

-- A single per-round record is both the Outbox and durable consumer Inbox/task.
CREATE TABLE IF NOT EXISTS oj_judge_task (
    id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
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
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_judge_task_round (submission_id, evaluation_round),
    KEY idx_judge_task_dispatch (state, published_at, next_dispatch_at, id),
    KEY idx_judge_task_ready (state, received_at, id),
    KEY idx_judge_task_execution (state, next_execution_at, id),
    KEY idx_judge_task_lease (state, lease_until, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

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
    created_at DATETIME NOT NULL,
    UNIQUE KEY uk_submission_case (submission_id, case_index)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_contest (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    title VARCHAR(255) NOT NULL,
    description MEDIUMTEXT NOT NULL,
    scoring_mode VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    start_at DATETIME NOT NULL,
    end_at DATETIME NOT NULL,
    registration_start_at DATETIME NOT NULL,
    registration_end_at DATETIME NOT NULL,
    -- Reserved for the deferred scoreboard freeze. Teachers may write and read it through
    -- the save DTO and admin VO, but the first release produces no freeze behaviour; the
    -- leaderboard query can later accept it as an optional upper bound.
    freeze_at DATETIME,
    -- Contest-level switch: whether this contest stops hiding its problems from the public
    -- library after it ends. Only meaningful once the contest is ENDED or CANCELLED.
    problems_public TINYINT(1) NOT NULL DEFAULT 0,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    KEY idx_contest_status_start (status, start_at),
    KEY idx_contest_problems_public (problems_public),
    CONSTRAINT chk_oj_contest_scoring_mode CHECK (scoring_mode IN ('ICPC', 'IOI')),
    CONSTRAINT chk_oj_contest_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'CANCELLED')),
    CONSTRAINT chk_oj_contest_window CHECK (start_at < end_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_contest_problem (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    contest_id BIGINT NOT NULL,
    problem_id BIGINT NOT NULL,
    -- 1-based position in the contest problem list. Unique per contest, immutable once
    -- the contest is published.
    order_index INT NOT NULL,
    score INT NOT NULL DEFAULT 1,
    CONSTRAINT chk_oj_contest_problem_order CHECK (order_index >= 1),
    CONSTRAINT chk_oj_contest_problem_score CHECK (score >= 1 AND score <= 100000),
    -- The retired per-problem public_at column is gone; release is contest-level now.
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    UNIQUE KEY uk_contest_problem (contest_id, problem_id),
    UNIQUE KEY uk_contest_problem_order (contest_id, order_index),
    KEY idx_contest_problem_problem (problem_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_contest_registration (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    contest_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    UNIQUE KEY uk_contest_registration (contest_id, user_id),
    KEY idx_contest_registration_user (user_id, contest_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Idempotent migrations for databases created before the current schema.
-- Every compatibility DDL is guarded by information_schema instead of relying on
-- spring.sql.init.continue-on-error to hide a duplicate-column failure.
-- Add oj_submission_case.sample only when an older database does not have it.
SET @ddl_submission_case_sample = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_submission_case'
       AND column_name = 'sample') = 0,
    'ALTER TABLE oj_submission_case ADD COLUMN sample TINYINT(1) NOT NULL DEFAULT 0',
    'SELECT 1'
);
PREPARE stmt_submission_case_sample FROM @ddl_submission_case_sample;
EXECUTE stmt_submission_case_sample;
DEALLOCATE PREPARE stmt_submission_case_sample;

-- Add oj_submission_case.time_us only when an older database does not have it.
SET @ddl_submission_case_time_us = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_submission_case'
       AND column_name = 'time_us') = 0,
    'ALTER TABLE oj_submission_case ADD COLUMN time_us BIGINT NOT NULL DEFAULT -1',
    'SELECT 1'
);
PREPARE stmt_submission_case_time_us FROM @ddl_submission_case_time_us;
EXECUTE stmt_submission_case_time_us;
DEALLOCATE PREPARE stmt_submission_case_time_us;

-- Add oj_submission_case.cpu_time_us only when an older database does not have it.
SET @ddl_submission_case_cpu_time_us = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_submission_case'
       AND column_name = 'cpu_time_us') = 0,
    'ALTER TABLE oj_submission_case ADD COLUMN cpu_time_us BIGINT NOT NULL DEFAULT -1',
    'SELECT 1'
);
PREPARE stmt_submission_case_cpu_time_us FROM @ddl_submission_case_cpu_time_us;
EXECUTE stmt_submission_case_cpu_time_us;
DEALLOCATE PREPARE stmt_submission_case_cpu_time_us;

-- Add oj_submission_case.wall_time_us only when an older database does not have it.
SET @ddl_submission_case_wall_time_us = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_submission_case'
       AND column_name = 'wall_time_us') = 0,
    'ALTER TABLE oj_submission_case ADD COLUMN wall_time_us BIGINT NOT NULL DEFAULT -1',
    'SELECT 1'
);
PREPARE stmt_submission_case_wall_time_us FROM @ddl_submission_case_wall_time_us;
EXECUTE stmt_submission_case_wall_time_us;
DEALLOCATE PREPARE stmt_submission_case_wall_time_us;

-- Add oj_submission_case.raw_memory_kb only when an older database does not have it.
SET @ddl_submission_case_raw_memory_kb = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_submission_case'
       AND column_name = 'raw_memory_kb') = 0,
    'ALTER TABLE oj_submission_case ADD COLUMN raw_memory_kb BIGINT NOT NULL DEFAULT -1',
    'SELECT 1'
);
PREPARE stmt_submission_case_raw_memory_kb FROM @ddl_submission_case_raw_memory_kb;
EXECUTE stmt_submission_case_raw_memory_kb;
DEALLOCATE PREPARE stmt_submission_case_raw_memory_kb;

-- Add oj_submission_case.memory_baseline_kb only when an older database does not have it.
SET @ddl_submission_case_memory_baseline_kb = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_submission_case'
       AND column_name = 'memory_baseline_kb') = 0,
    'ALTER TABLE oj_submission_case ADD COLUMN memory_baseline_kb BIGINT NOT NULL DEFAULT 0',
    'SELECT 1'
);
PREPARE stmt_submission_case_memory_baseline_kb FROM @ddl_submission_case_memory_baseline_kb;
EXECUTE stmt_submission_case_memory_baseline_kb;
DEALLOCATE PREPARE stmt_submission_case_memory_baseline_kb;

-- Add oj_submission_case.metrics_version only when an older database does not have it.
SET @ddl_submission_case_metrics_version = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_submission_case'
       AND column_name = 'metrics_version') = 0,
    'ALTER TABLE oj_submission_case ADD COLUMN metrics_version VARCHAR(64) NOT NULL DEFAULT ''legacy-wall-rss-v1''',
    'SELECT 1'
);
PREPARE stmt_submission_case_metrics_version FROM @ddl_submission_case_metrics_version;
EXECUTE stmt_submission_case_metrics_version;
DEALLOCATE PREPARE stmt_submission_case_metrics_version;

-- Add oj_ai_test_generation.input_spec only when an older database does not have it.
SET @ddl_ai_test_generation_input_spec = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_test_generation'
       AND column_name = 'input_spec') = 0,
    'ALTER TABLE oj_ai_test_generation ADD COLUMN input_spec TEXT',
    'SELECT 1'
);
PREPARE stmt_ai_test_generation_input_spec FROM @ddl_ai_test_generation_input_spec;
EXECUTE stmt_ai_test_generation_input_spec;
DEALLOCATE PREPARE stmt_ai_test_generation_input_spec;

-- Add oj_ai_test_generation.stage only when an older database does not have it.
SET @ddl_ai_test_generation_stage = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_test_generation'
       AND column_name = 'stage') = 0,
    'ALTER TABLE oj_ai_test_generation ADD COLUMN stage VARCHAR(32)',
    'SELECT 1'
);
PREPARE stmt_ai_test_generation_stage FROM @ddl_ai_test_generation_stage;
EXECUTE stmt_ai_test_generation_stage;
DEALLOCATE PREPARE stmt_ai_test_generation_stage;

-- Add oj_ai_test_input_candidate.expected_output only when an older database does not have it.
SET @ddl_ai_candidate_expected_output = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_test_input_candidate'
       AND column_name = 'expected_output') = 0,
    'ALTER TABLE oj_ai_test_input_candidate ADD COLUMN expected_output MEDIUMTEXT',
    'SELECT 1'
);
PREPARE stmt_ai_candidate_expected_output FROM @ddl_ai_candidate_expected_output;
EXECUTE stmt_ai_candidate_expected_output;
DEALLOCATE PREPARE stmt_ai_candidate_expected_output;

-- Add oj_ai_test_input_candidate.validation_detail only when an older database does not have it.
SET @ddl_ai_candidate_validation_detail = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_test_input_candidate'
       AND column_name = 'validation_detail') = 0,
    'ALTER TABLE oj_ai_test_input_candidate ADD COLUMN validation_detail TEXT',
    'SELECT 1'
);
PREPARE stmt_ai_candidate_validation_detail FROM @ddl_ai_candidate_validation_detail;
EXECUTE stmt_ai_candidate_validation_detail;
DEALLOCATE PREPARE stmt_ai_candidate_validation_detail;

-- Add oj_ai_test_input_candidate.solution_agreement only when an older database does not have it.
SET @ddl_ai_candidate_solution_agreement = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_test_input_candidate'
       AND column_name = 'solution_agreement') = 0,
    'ALTER TABLE oj_ai_test_input_candidate ADD COLUMN solution_agreement VARCHAR(32)',
    'SELECT 1'
);
PREPARE stmt_ai_candidate_solution_agreement FROM @ddl_ai_candidate_solution_agreement;
EXECUTE stmt_ai_candidate_solution_agreement;
DEALLOCATE PREPARE stmt_ai_candidate_solution_agreement;

-- Add oj_ai_test_input_candidate.oracle_fingerprint only when an older database does not have it.
SET @ddl_ai_candidate_oracle_fingerprint = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_test_input_candidate'
       AND column_name = 'oracle_fingerprint') = 0,
    'ALTER TABLE oj_ai_test_input_candidate ADD COLUMN oracle_fingerprint VARCHAR(64)',
    'SELECT 1'
);
PREPARE stmt_ai_candidate_oracle_fingerprint FROM @ddl_ai_candidate_oracle_fingerprint;
EXECUTE stmt_ai_candidate_oracle_fingerprint;
DEALLOCATE PREPARE stmt_ai_candidate_oracle_fingerprint;

-- Add oj_ai_test_input_candidate.discrimination_score only when an older database does not have it.
SET @ddl_ai_candidate_discrimination_score = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_test_input_candidate'
       AND column_name = 'discrimination_score') = 0,
    'ALTER TABLE oj_ai_test_input_candidate ADD COLUMN discrimination_score INT',
    'SELECT 1'
);
PREPARE stmt_ai_candidate_discrimination_score FROM @ddl_ai_candidate_discrimination_score;
EXECUTE stmt_ai_candidate_discrimination_score;
DEALLOCATE PREPARE stmt_ai_candidate_discrimination_score;

-- Add oj_ai_test_input_candidate.reviewed_by only when an older database does not have it.
SET @ddl_ai_candidate_reviewed_by = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_test_input_candidate'
       AND column_name = 'reviewed_by') = 0,
    'ALTER TABLE oj_ai_test_input_candidate ADD COLUMN reviewed_by BIGINT',
    'SELECT 1'
);
PREPARE stmt_ai_candidate_reviewed_by FROM @ddl_ai_candidate_reviewed_by;
EXECUTE stmt_ai_candidate_reviewed_by;
DEALLOCATE PREPARE stmt_ai_candidate_reviewed_by;

-- Add oj_ai_test_input_candidate.reviewed_at only when an older database does not have it.
SET @ddl_ai_candidate_reviewed_at = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_test_input_candidate'
       AND column_name = 'reviewed_at') = 0,
    'ALTER TABLE oj_ai_test_input_candidate ADD COLUMN reviewed_at DATETIME',
    'SELECT 1'
);
PREPARE stmt_ai_candidate_reviewed_at FROM @ddl_ai_candidate_reviewed_at;
EXECUTE stmt_ai_candidate_reviewed_at;
DEALLOCATE PREPARE stmt_ai_candidate_reviewed_at;

-- Add oj_problem.difficulty only when an older database does not have it.
SET @ddl_problem_difficulty = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_problem'
       AND column_name = 'difficulty') = 0,
    'ALTER TABLE oj_problem ADD COLUMN difficulty VARCHAR(16) NOT NULL DEFAULT ''UNSET''',
    'SELECT 1'
);
PREPARE stmt_problem_difficulty FROM @ddl_problem_difficulty;
EXECUTE stmt_problem_difficulty;
DEALLOCATE PREPARE stmt_problem_difficulty;

-- Add oj_problem.statement_format only when an older database does not have it.
SET @ddl_problem_statement_format = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_problem'
       AND column_name = 'statement_format') = 0,
    'ALTER TABLE oj_problem ADD COLUMN statement_format VARCHAR(16) NOT NULL DEFAULT ''PLAIN''',
    'SELECT 1'
);
PREPARE stmt_problem_statement_format FROM @ddl_problem_statement_format;
EXECUTE stmt_problem_statement_format;
DEALLOCATE PREPARE stmt_problem_statement_format;

-- Add oj_problem.statement_content only when an older database does not have it.
SET @ddl_problem_statement_content = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_problem'
       AND column_name = 'statement_content') = 0,
    'ALTER TABLE oj_problem ADD COLUMN statement_content MEDIUMTEXT',
    'SELECT 1'
);
PREPARE stmt_problem_statement_content FROM @ddl_problem_statement_content;
EXECUTE stmt_problem_statement_content;
DEALLOCATE PREPARE stmt_problem_statement_content;

-- Add oj_problem.archived only when an older database does not have it.
SET @ddl_problem_archived = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_problem'
       AND column_name = 'archived') = 0,
    'ALTER TABLE oj_problem ADD COLUMN archived TINYINT(1) NOT NULL DEFAULT 0',
    'SELECT 1'
);
PREPARE stmt_problem_archived FROM @ddl_problem_archived;
EXECUTE stmt_problem_archived;
DEALLOCATE PREPARE stmt_problem_archived;

-- Publication is a security boundary. Remember whether this startup had to
-- introduce the column so pre-publication legacy rows can remain public while
-- corrupt values in an already-versioned column are quarantined as DRAFT.
SET @problem_publication_status_added = (
    SELECT IF(COUNT(*) = 0, 1, 0)
    FROM information_schema.columns
    WHERE table_schema = DATABASE()
      AND table_name = 'oj_problem'
      AND column_name = 'publication_status'
);
SET @ddl_problem_publication_status = IF(
    @problem_publication_status_added = 1,
    -- Keep the old rows distinguishable during the migration.  Adding a
    -- NOT NULL column with a DRAFT default would fill every legacy row with
    -- DRAFT before the normalization UPDATE below gets a chance to mark it
    -- as public.
    'ALTER TABLE oj_problem ADD COLUMN publication_status VARCHAR(16) NULL',
    'SELECT 1'
);
PREPARE stmt_problem_publication_status FROM @ddl_problem_publication_status;
EXECUTE stmt_problem_publication_status;
DEALLOCATE PREPARE stmt_problem_publication_status;

-- If the column was absent, all existing rows predate publication states and
-- remain public by default. The post-migration default is DRAFT so future
-- writes that forget the explicit publication command fail closed. If the
-- column already existed, null/blank/unknown values are corruption or
-- incomplete migration and are quarantined as DRAFT.
UPDATE oj_problem
SET publication_status = CASE
    WHEN @problem_publication_status_added = 1
         AND (publication_status IS NULL OR TRIM(publication_status) = '')
        THEN 'PUBLISHED'
    WHEN UPPER(TRIM(COALESCE(publication_status, ''))) = 'PUBLISHED'
        THEN 'PUBLISHED'
    WHEN UPPER(TRIM(COALESCE(publication_status, ''))) = 'DRAFT'
        THEN 'DRAFT'
    ELSE 'DRAFT'
END;

-- Repair an older nullable definition and make accidental future inserts
-- private by default after values have been normalized.
ALTER TABLE oj_problem
    MODIFY COLUMN publication_status VARCHAR(16) NOT NULL DEFAULT 'DRAFT';

-- Add the invariant only when it is not already present.
SET @ddl_problem_publication_check = IF(
    (SELECT COUNT(*) FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_problem'
       AND constraint_name = 'chk_oj_problem_publication_status') = 0,
    'ALTER TABLE oj_problem ADD CONSTRAINT chk_oj_problem_publication_status CHECK (publication_status IN (''DRAFT'', ''PUBLISHED''))',
    'SELECT 1'
);
PREPARE stmt_problem_publication_check FROM @ddl_problem_publication_check;
EXECUTE stmt_problem_publication_check;
DEALLOCATE PREPARE stmt_problem_publication_check;

-- Add oj_problem.next_case_index only when an older database does not have it.
SET @ddl_problem_next_case_index = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_problem'
       AND column_name = 'next_case_index') = 0,
    'ALTER TABLE oj_problem ADD COLUMN next_case_index INT NOT NULL DEFAULT 1',
    'SELECT 1'
);
PREPARE stmt_problem_next_case_index FROM @ddl_problem_next_case_index;
EXECUTE stmt_problem_next_case_index;
DEALLOCATE PREPARE stmt_problem_next_case_index;

SET @ddl_ai_problem_tags = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = 'oj_ai_problem_generation'
       AND column_name = 'tag_codes') = 0,
    'ALTER TABLE oj_ai_problem_generation ADD COLUMN tag_codes TEXT NULL',
    'SELECT 1'
);
PREPARE stmt_ai_problem_tags FROM @ddl_ai_problem_tags;
EXECUTE stmt_ai_problem_tags;
DEALLOCATE PREPARE stmt_ai_problem_tags;

-- Add oj_ai_problem_generation.candidate_version only when an older database does not have it.
SET @ddl_ai_problem_generation_candidate_version = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_problem_generation'
       AND column_name = 'candidate_version') = 0,
    'ALTER TABLE oj_ai_problem_generation ADD COLUMN candidate_version VARCHAR(64)',
    'SELECT 1'
);
PREPARE stmt_ai_problem_generation_candidate_version FROM @ddl_ai_problem_generation_candidate_version;
EXECUTE stmt_ai_problem_generation_candidate_version;
DEALLOCATE PREPARE stmt_ai_problem_generation_candidate_version;

-- Add oj_ai_problem_generation.publication_idempotency_key only when an older database does not have it.
SET @ddl_ai_problem_generation_publication_key = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_problem_generation'
       AND column_name = 'publication_idempotency_key') = 0,
    'ALTER TABLE oj_ai_problem_generation ADD COLUMN publication_idempotency_key VARCHAR(128)',
    'SELECT 1'
);
PREPARE stmt_ai_problem_generation_publication_key FROM @ddl_ai_problem_generation_publication_key;
EXECUTE stmt_ai_problem_generation_publication_key;
DEALLOCATE PREPARE stmt_ai_problem_generation_publication_key;

-- Add oj_ai_problem_generation.published_by only when an older database does not have it.
SET @ddl_ai_problem_generation_published_by = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_problem_generation'
       AND column_name = 'published_by') = 0,
    'ALTER TABLE oj_ai_problem_generation ADD COLUMN published_by BIGINT',
    'SELECT 1'
);
PREPARE stmt_ai_problem_generation_published_by FROM @ddl_ai_problem_generation_published_by;
EXECUTE stmt_ai_problem_generation_published_by;
DEALLOCATE PREPARE stmt_ai_problem_generation_published_by;

-- Add oj_ai_problem_generation.published_at only when an older database does not have it.
SET @ddl_ai_problem_generation_published_at = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_ai_problem_generation'
       AND column_name = 'published_at') = 0,
    'ALTER TABLE oj_ai_problem_generation ADD COLUMN published_at DATETIME',
    'SELECT 1'
);
PREPARE stmt_ai_problem_generation_published_at FROM @ddl_ai_problem_generation_published_at;
EXECUTE stmt_ai_problem_generation_published_at;
DEALLOCATE PREPARE stmt_ai_problem_generation_published_at;

-- Idempotent controlled seed catalog for problem knowledge tags.
INSERT IGNORE INTO oj_knowledge_tag (code, category, display_name, active, created_at, updated_at) VALUES
('ALGORITHM_DP', 'ALGORITHM', '动态规划', 1, NOW(), NOW()),
('ALGORITHM_BINARY_SEARCH', 'ALGORITHM', '二分查找', 1, NOW(), NOW()),
('ALGORITHM_GRAPH', 'ALGORITHM', '图论', 1, NOW(), NOW()),
('ALGORITHM_GREEDY', 'ALGORITHM', '贪心', 1, NOW(), NOW()),
('ALGORITHM_SORTING', 'ALGORITHM', '排序', 1, NOW(), NOW()),
('ALGORITHM_DIVIDE_CONQUER', 'ALGORITHM', '分治', 1, NOW(), NOW()),
('ALGORITHM_BACKTRACKING', 'ALGORITHM', '回溯', 1, NOW(), NOW()),
('ALGORITHM_STRING', 'ALGORITHM', '字符串算法', 1, NOW(), NOW()),
('DATA_STRUCTURE_ARRAY', 'DATA_STRUCTURE', '数组', 1, NOW(), NOW()),
('DATA_STRUCTURE_LINKED_LIST', 'DATA_STRUCTURE', '链表', 1, NOW(), NOW()),
('DATA_STRUCTURE_STACK', 'DATA_STRUCTURE', '栈', 1, NOW(), NOW()),
('DATA_STRUCTURE_QUEUE', 'DATA_STRUCTURE', '队列', 1, NOW(), NOW()),
('DATA_STRUCTURE_HASH', 'DATA_STRUCTURE', '哈希表', 1, NOW(), NOW()),
('DATA_STRUCTURE_TREE', 'DATA_STRUCTURE', '树', 1, NOW(), NOW()),
('DATA_STRUCTURE_SEGMENT_TREE', 'DATA_STRUCTURE', '线段树', 1, NOW(), NOW()),
('DATA_STRUCTURE_UNION_FIND', 'DATA_STRUCTURE', '并查集', 1, NOW(), NOW()),
('DATA_STRUCTURE_HEAP', 'DATA_STRUCTURE', '堆', 1, NOW(), NOW()),
('DATA_STRUCTURE_GRAPH', 'DATA_STRUCTURE', '图', 1, NOW(), NOW()),
('TECHNIQUE_PREFIX_SUM', 'TECHNIQUE', '前缀和', 1, NOW(), NOW()),
('TECHNIQUE_TWO_POINTERS', 'TECHNIQUE', '双指针', 1, NOW(), NOW()),
('TECHNIQUE_SLIDING_WINDOW', 'TECHNIQUE', '滑动窗口', 1, NOW(), NOW()),
('TECHNIQUE_RECURSION', 'TECHNIQUE', '递归', 1, NOW(), NOW()),
('TECHNIQUE_MEMOIZATION', 'TECHNIQUE', '记忆化', 1, NOW(), NOW()),
('TECHNIQUE_MONOTONIC_STACK', 'TECHNIQUE', '单调栈', 1, NOW(), NOW()),
('TECHNIQUE_DIFFERENCE_ARRAY', 'TECHNIQUE', '差分', 1, NOW(), NOW()),
('TECHNIQUE_BINARY_LIFTING', 'TECHNIQUE', '倍增', 1, NOW(), NOW()),
('SYNTAX_STL', 'SYNTAX', 'STL/集合类', 1, NOW(), NOW()),
('SYNTAX_GENERICS', 'SYNTAX', '泛型', 1, NOW(), NOW()),
('SYNTAX_LAMBDA', 'SYNTAX', 'Lambda', 1, NOW(), NOW()),
('SYNTAX_STREAM', 'SYNTAX', 'Stream API', 1, NOW(), NOW()),
('SYNTAX_POINTERS', 'SYNTAX', '指针', 1, NOW(), NOW()),
('SYNTAX_RECURSIVE_TYPES', 'SYNTAX', '递归类型', 1, NOW(), NOW());
-- Keep the persisted case-index high-water mark above all legacy rows.
UPDATE oj_problem p
LEFT JOIN (
    SELECT problem_id, COALESCE(MAX(case_index) + 1, 1) AS next_index
    FROM oj_test_case
    GROUP BY problem_id
) c ON c.problem_id = p.id
SET p.next_case_index = GREATEST(COALESCE(p.next_case_index, 1), COALESCE(c.next_index, 1));

-- CREATE INDEX has no IF NOT EXISTS form in MySQL. Use the metadata table so this
-- migration also works for existing databases without logging a duplicate-index error.
SET @create_problem_archived_index = (
    SELECT IF(
        COUNT(*) = 0,
        'CREATE INDEX idx_problem_archived ON oj_problem (archived, created_at)',
        'SELECT 1'
    )
    FROM information_schema.statistics
    WHERE table_schema = DATABASE()
      AND table_name = 'oj_problem'
      AND index_name = 'idx_problem_archived'
);
PREPARE create_problem_archived_index_statement FROM @create_problem_archived_index;
EXECUTE create_problem_archived_index_statement;
DEALLOCATE PREPARE create_problem_archived_index_statement;

-- Public list queries must be able to apply publication and archive filters together.
SET @create_problem_publication_index = (
    SELECT IF(
        COUNT(*) = 0,
        'CREATE INDEX idx_problem_publication ON oj_problem (publication_status, archived, created_at)',
        'SELECT 1'
    )
    FROM information_schema.statistics
    WHERE table_schema = DATABASE()
      AND table_name = 'oj_problem'
      AND index_name = 'idx_problem_publication'
);
PREPARE create_problem_publication_index_statement FROM @create_problem_publication_index;
EXECUTE create_problem_publication_index_statement;
DEALLOCATE PREPARE create_problem_publication_index_statement;
-- Keep the solved-state query indexed on legacy databases too.
SET @create_submission_user_problem_verdict_index = (
    SELECT IF(
        COUNT(*) = 0,
        'CREATE INDEX idx_submission_user_problem_verdict ON oj_submission (user_id, problem_id, status, verdict)',
        'SELECT 1'
    )
    FROM information_schema.statistics
    WHERE table_schema = DATABASE()
      AND table_name = 'oj_submission'
      AND index_name = 'idx_submission_user_problem_verdict'
);
PREPARE create_submission_user_problem_verdict_index_statement FROM @create_submission_user_problem_verdict_index;
EXECUTE create_submission_user_problem_verdict_index_statement;
DEALLOCATE PREPARE create_submission_user_problem_verdict_index_statement;

-- Add oj_submission.contest_id only when an older database does not have it.
SET @ddl_submission_contest_id = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_submission'
       AND column_name = 'contest_id') = 0,
    'ALTER TABLE oj_submission ADD COLUMN contest_id BIGINT NULL',
    'SELECT 1'
);
PREPARE stmt_submission_contest_id FROM @ddl_submission_contest_id;
EXECUTE stmt_submission_contest_id;
DEALLOCATE PREPARE stmt_submission_contest_id;

-- Add oj_submission.score only when an older database does not have it.
SET @ddl_submission_score = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_submission'
       AND column_name = 'score') = 0,
    'ALTER TABLE oj_submission ADD COLUMN score INT NULL',
    'SELECT 1'
);
PREPARE stmt_submission_score FROM @ddl_submission_score;
EXECUTE stmt_submission_score;
DEALLOCATE PREPARE stmt_submission_score;

-- Add oj_submission.score_computed_at only when an older database does not have it.
SET @ddl_submission_score_computed_at = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_submission'
       AND column_name = 'score_computed_at') = 0,
    'ALTER TABLE oj_submission ADD COLUMN score_computed_at DATETIME NULL',
    'SELECT 1'
);
PREPARE stmt_submission_score_computed_at FROM @ddl_submission_score_computed_at;
EXECUTE stmt_submission_score_computed_at;
DEALLOCATE PREPARE stmt_submission_score_computed_at;

-- Leaderboard aggregation filters submissions by contest and groups them per user.
SET @create_submission_contest_user_index = (
    SELECT IF(
        COUNT(*) = 0,
        'CREATE INDEX idx_submission_contest_user ON oj_submission (contest_id, user_id)',
        'SELECT 1'
    )
    FROM information_schema.statistics
    WHERE table_schema = DATABASE()
      AND table_name = 'oj_submission'
      AND index_name = 'idx_submission_contest_user'
);
PREPARE create_submission_contest_user_index_statement FROM @create_submission_contest_user_index;
EXECUTE create_submission_contest_user_index_statement;
DEALLOCATE PREPARE create_submission_contest_user_index_statement;

-- Judging-data corrections rejudge one contest problem at a time.
SET @create_submission_contest_problem_index = (
    SELECT IF(
        COUNT(*) = 0,
        'CREATE INDEX idx_submission_contest_problem ON oj_submission (contest_id, problem_id)',
        'SELECT 1'
    )
    FROM information_schema.statistics
    WHERE table_schema = DATABASE()
      AND table_name = 'oj_submission'
      AND index_name = 'idx_submission_contest_problem'
);
PREPARE create_submission_contest_problem_index_statement FROM @create_submission_contest_problem_index;
EXECUTE create_submission_contest_problem_index_statement;
DEALLOCATE PREPARE create_submission_contest_problem_index_statement;


-- The per-problem public_at column is retired and is never recreated.

-- Add oj_contest.problems_public only when an older database does not have it.
SET @ddl_contest_problems_public = IF(
  (SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'oj_contest'
     AND column_name = 'problems_public') = 0,
  'ALTER TABLE oj_contest ADD COLUMN problems_public TINYINT(1) NOT NULL DEFAULT 0',
  'SELECT 1');
PREPARE stmt_contest_problems_public FROM @ddl_contest_problems_public;
EXECUTE stmt_contest_problems_public;
DEALLOCATE PREPARE stmt_contest_problems_public;

-- Add oj_submission.rejudge_round only when an older database does not have it.
SET @ddl_submission_rejudge_round = IF(
  (SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'oj_submission'
     AND column_name = 'rejudge_round') = 0,
  'ALTER TABLE oj_submission ADD COLUMN rejudge_round BIGINT NOT NULL DEFAULT 0',
  'SELECT 1');
PREPARE stmt_submission_rejudge_round FROM @ddl_submission_rejudge_round;
EXECUTE stmt_submission_rejudge_round;
DEALLOCATE PREPARE stmt_submission_rejudge_round;

-- Preserve every legacy result and round. Do not backfill a version using current problem data.
SET @ddl_submission_evaluation_version = IF(
  (SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE() AND table_name = 'oj_submission'
     AND column_name = 'evaluation_version') = 0,
  'ALTER TABLE oj_submission ADD COLUMN evaluation_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin',
  'SELECT 1');
PREPARE stmt_submission_evaluation_version FROM @ddl_submission_evaluation_version;
EXECUTE stmt_submission_evaluation_version;
DEALLOCATE PREPARE stmt_submission_evaluation_version;

SET @ddl_submission_evaluation_scoring = IF(
  (SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE() AND table_name = 'oj_submission'
     AND column_name = 'evaluation_scoring_policy') = 0,
  'ALTER TABLE oj_submission ADD COLUMN evaluation_scoring_policy VARCHAR(32)',
  'SELECT 1');
PREPARE stmt_submission_evaluation_scoring FROM @ddl_submission_evaluation_scoring;
EXECUTE stmt_submission_evaluation_scoring;
DEALLOCATE PREPARE stmt_submission_evaluation_scoring;

-- Nullable by design: do not invent historic contest scoring context.
SET @ddl_submission_evaluation_score = IF(
  (SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE() AND table_name = 'oj_submission'
     AND column_name = 'evaluation_problem_score') = 0,
  'ALTER TABLE oj_submission ADD COLUMN evaluation_problem_score INT NULL',
  'SELECT 1');
PREPARE stmt_submission_evaluation_score FROM @ddl_submission_evaluation_score;
EXECUTE stmt_submission_evaluation_score;
DEALLOCATE PREPARE stmt_submission_evaluation_score;

-- Add oj_submission.test_submission only when an older database does not have it.
SET @ddl_submission_test_submission = IF(
  (SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'oj_submission'
     AND column_name = 'test_submission') = 0,
  'ALTER TABLE oj_submission ADD COLUMN test_submission TINYINT(1) NOT NULL DEFAULT 0',
  'SELECT 1');
PREPARE stmt_submission_test_submission FROM @ddl_submission_test_submission;
EXECUTE stmt_submission_test_submission;
DEALLOCATE PREPARE stmt_submission_test_submission;

-- Widen oj_submission.score to BIGINT on older databases (IOI totals accumulate in long).
SET @ddl_submission_score_bigint = IF(
  (SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'oj_submission'
     AND column_name = 'score'
     AND data_type IN ('int', 'integer', 'smallint', 'tinyint', 'mediumint')) > 0,
  'ALTER TABLE oj_submission MODIFY COLUMN score BIGINT NULL',
  'SELECT 1');
PREPARE stmt_submission_score_bigint FROM @ddl_submission_score_bigint;
EXECUTE stmt_submission_score_bigint;
DEALLOCATE PREPARE stmt_submission_score_bigint;

-- Add the leaderboard sort index only when an older database does not have it.
SET @ddl_submission_contest_index = IF(
  (SELECT COUNT(*) FROM information_schema.statistics
   WHERE table_schema = DATABASE()
     AND table_name = 'oj_submission'
     AND index_name = 'idx_submission_contest') = 0,
  'ALTER TABLE oj_submission ADD KEY idx_submission_contest (contest_id, created_at, id)',
  'SELECT 1');
PREPARE stmt_submission_contest_index FROM @ddl_submission_contest_index;
EXECUTE stmt_submission_contest_index;
DEALLOCATE PREPARE stmt_submission_contest_index;
-- Add oj_contest.freeze_at only when an older database does not have it.
SET @ddl_contest_freeze_at = IF(
    (SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'oj_contest'
       AND column_name = 'freeze_at') = 0,
    'ALTER TABLE oj_contest ADD COLUMN freeze_at DATETIME NULL',
    'SELECT 1'
);
PREPARE stmt_contest_freeze_at FROM @ddl_contest_freeze_at;
EXECUTE stmt_contest_freeze_at;
DEALLOCATE PREPARE stmt_contest_freeze_at;

SET @ddl_submission_idempotency = IF(
  (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE()
    AND table_name = 'oj_submission' AND column_name = 'idempotency_key') = 0,
  'ALTER TABLE oj_submission ADD COLUMN idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin',
  'SELECT 1');
PREPARE stmt_submission_idempotency FROM @ddl_submission_idempotency;
EXECUTE stmt_submission_idempotency;
DEALLOCATE PREPARE stmt_submission_idempotency;

SET @ddl_submission_idempotency_index = IF(
  (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE()
    AND table_name = 'oj_submission' AND index_name = 'uk_submission_user_idempotency') = 0,
  'CREATE UNIQUE INDEX uk_submission_user_idempotency ON oj_submission (user_id, idempotency_key)',
  'SELECT 1');
PREPARE stmt_submission_idempotency_index FROM @ddl_submission_idempotency_index;
EXECUTE stmt_submission_idempotency_index;
DEALLOCATE PREPARE stmt_submission_idempotency_index;

SET @ddl_submission_capacity_index = IF(
  (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE()
    AND table_name = 'oj_submission' AND index_name = 'idx_submission_status_user') = 0,
  'CREATE INDEX idx_submission_status_user ON oj_submission (status, user_id)', 'SELECT 1');
PREPARE stmt_submission_capacity_index FROM @ddl_submission_capacity_index;
EXECUTE stmt_submission_capacity_index;
DEALLOCATE PREPARE stmt_submission_capacity_index;

-- Upgrade with applications stopped. Preserve fixed versions, source, round and finished results.
-- Unversioned pending legacy rows need the explicit fixed-evaluation migration first.
INSERT INTO oj_judge_task (id, submission_id, evaluation_round, state, next_dispatch_at, created_at, updated_at)
SELECT UUID(), s.id, COALESCE(s.rejudge_round, 0), 'WAITING_DISPATCH', CURRENT_TIMESTAMP(6),
       CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6)
FROM oj_submission s WHERE s.status = 'QUEUED' AND s.evaluation_version IS NOT NULL
AND NOT EXISTS (SELECT 1 FROM oj_judge_task t WHERE t.submission_id = s.id
               AND t.evaluation_round = COALESCE(s.rejudge_round, 0));
UPDATE oj_submission s JOIN oj_judge_task t ON t.submission_id = s.id AND t.evaluation_round = s.rejudge_round
SET s.status = 'WAITING_DISPATCH' WHERE s.status = 'QUEUED' AND t.state = 'WAITING_DISPATCH';

-- Ticket 10: immutable result events and bounded execution audit are submission-owned.
CREATE TABLE IF NOT EXISTS oj_judge_execution_audit (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    task_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    evaluation_round BIGINT NOT NULL,
    attempt BIGINT NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    actor_id BIGINT,
    request_key VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    reason VARCHAR(200),
    next_execution_at DATETIME(6),
    created_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_judge_audit_event (task_id, attempt, event_type),
    UNIQUE KEY uk_judge_manual_request (task_id, request_key),
    KEY idx_judge_audit_task (task_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_submission_result_outbox (
    id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    schema_version INT NOT NULL,
    task_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    submission_id BIGINT NOT NULL,
    evaluation_round BIGINT NOT NULL,
    attempt BIGINT NOT NULL,
    status VARCHAR(64) NOT NULL,
    verdict VARCHAR(64) NOT NULL,
    score INT,
    evaluation_version VARCHAR(64),
    created_at DATETIME(6) NOT NULL,
    published_at DATETIME(6),
    UNIQUE KEY uk_submission_result_attempt (task_id, attempt),
    KEY idx_submission_result_publish (published_at, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET @ddl_judge_execution_fencing_token = IF(
    (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='oj_judge_task' AND column_name='fencing_token')=0,
    'ALTER TABLE oj_judge_task ADD COLUMN fencing_token BIGINT NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE stmt_judge_execution_fencing_token FROM @ddl_judge_execution_fencing_token;
EXECUTE stmt_judge_execution_fencing_token;
DEALLOCATE PREPARE stmt_judge_execution_fencing_token;

SET @ddl_judge_execution_attempt_started = IF(
    (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='oj_judge_task' AND column_name='attempt_started')=0,
    'ALTER TABLE oj_judge_task ADD COLUMN attempt_started TINYINT(1) NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE stmt_judge_execution_attempt_started FROM @ddl_judge_execution_attempt_started;
EXECUTE stmt_judge_execution_attempt_started;
DEALLOCATE PREPARE stmt_judge_execution_attempt_started;

SET @ddl_judge_execution_cycle_attempts = IF(
    (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='oj_judge_task' AND column_name='cycle_attempts')=0,
    'ALTER TABLE oj_judge_task ADD COLUMN cycle_attempts INT NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE stmt_judge_execution_cycle_attempts FROM @ddl_judge_execution_cycle_attempts;
EXECUTE stmt_judge_execution_cycle_attempts;
DEALLOCATE PREPARE stmt_judge_execution_cycle_attempts;

SET @ddl_judge_execution_lease_owner = IF(
    (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='oj_judge_task' AND column_name='lease_owner')=0,
    'ALTER TABLE oj_judge_task ADD COLUMN lease_owner VARCHAR(36) NULL', 'SELECT 1');
PREPARE stmt_judge_execution_lease_owner FROM @ddl_judge_execution_lease_owner;
EXECUTE stmt_judge_execution_lease_owner;
DEALLOCATE PREPARE stmt_judge_execution_lease_owner;

SET @ddl_judge_execution_lease_until = IF(
    (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='oj_judge_task' AND column_name='lease_until')=0,
    'ALTER TABLE oj_judge_task ADD COLUMN lease_until DATETIME(6) NULL', 'SELECT 1');
PREPARE stmt_judge_execution_lease_until FROM @ddl_judge_execution_lease_until;
EXECUTE stmt_judge_execution_lease_until;
DEALLOCATE PREPARE stmt_judge_execution_lease_until;

SET @ddl_judge_execution_next_execution_at = IF(
    (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='oj_judge_task' AND column_name='next_execution_at')=0,
    'ALTER TABLE oj_judge_task ADD COLUMN next_execution_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)', 'SELECT 1');
PREPARE stmt_judge_execution_next_execution_at FROM @ddl_judge_execution_next_execution_at;
EXECUTE stmt_judge_execution_next_execution_at;
DEALLOCATE PREPARE stmt_judge_execution_next_execution_at;

SET @ddl_judge_execution_last_execution_error = IF(
    (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='oj_judge_task' AND column_name='last_execution_error')=0,
    'ALTER TABLE oj_judge_task ADD COLUMN last_execution_error VARCHAR(64) NULL', 'SELECT 1');
PREPARE stmt_judge_execution_last_execution_error FROM @ddl_judge_execution_last_execution_error;
EXECUTE stmt_judge_execution_last_execution_error;
DEALLOCATE PREPARE stmt_judge_execution_last_execution_error;

SET @ddl_idx_judge_task_execution = IF(
    (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='oj_judge_task' AND index_name='idx_judge_task_execution')=0,
    'CREATE INDEX idx_judge_task_execution ON oj_judge_task (state,next_execution_at,id)','SELECT 1');
PREPARE stmt_idx_judge_task_execution FROM @ddl_idx_judge_task_execution;
EXECUTE stmt_idx_judge_task_execution;
DEALLOCATE PREPARE stmt_idx_judge_task_execution;

SET @ddl_idx_judge_task_lease = IF(
    (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='oj_judge_task' AND index_name='idx_judge_task_lease')=0,
    'CREATE INDEX idx_judge_task_lease ON oj_judge_task (state,lease_until,id)','SELECT 1');
PREPARE stmt_idx_judge_task_lease FROM @ddl_idx_judge_task_lease;
EXECUTE stmt_idx_judge_task_lease;
DEALLOCATE PREPARE stmt_idx_judge_task_lease;

SET @ddl_judge_max_attempts = IF(
    (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='oj_judge_task' AND column_name='max_attempts')=0,
    'ALTER TABLE oj_judge_task ADD COLUMN max_attempts INT NOT NULL DEFAULT 0','SELECT 1');
PREPARE stmt_judge_max_attempts FROM @ddl_judge_max_attempts;
EXECUTE stmt_judge_max_attempts;
DEALLOCATE PREPARE stmt_judge_max_attempts;

-- Offline migration: a pre-lease worker already used an execution attempt; do not forget that budget.
UPDATE oj_judge_task SET attempt_started=1, cycle_attempts=execution_attempts
WHERE state='RUNNING' AND fencing_token=0 AND lease_owner IS NULL AND execution_attempts>0 AND cycle_attempts=0;

-- Submission-owned command inbox: request replay never creates another evaluation round.
CREATE TABLE IF NOT EXISTS oj_submission_rejudge_request (
    id VARCHAR(36) PRIMARY KEY,
    request_hash VARCHAR(64) NOT NULL,
    cursor_submission_id BIGINT NOT NULL DEFAULT 0,
    last_submission_id BIGINT,
    superseded TINYINT(1) NOT NULL DEFAULT 0,
    completed_at DATETIME(6),
    created_at DATETIME(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Contest-owned durable handoff. Fixed evaluation/scoring context is committed with metadata.
CREATE TABLE IF NOT EXISTS oj_contest_rejudge_outbox (
    id VARCHAR(36) PRIMARY KEY,
    sequence_id BIGINT NOT NULL AUTO_INCREMENT UNIQUE,
    contest_id BIGINT NOT NULL,
    problem_id BIGINT NOT NULL,
    payload_json TEXT NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL,
    lease_owner VARCHAR(36),
    lease_until DATETIME(6),
    completed_at DATETIME(6),
    last_error VARCHAR(64),
    created_at DATETIME(6) NOT NULL,
    KEY idx_contest_rejudge_due (completed_at,next_attempt_at,id),
    KEY idx_contest_rejudge_pending (contest_id,problem_id,completed_at,sequence_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_submission_rejudge_fence (
    contest_id BIGINT NOT NULL,
    problem_id BIGINT NOT NULL,
    change_sequence BIGINT NOT NULL DEFAULT 0,
    request_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (contest_id,problem_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET @ddl_submission_rejudge_cursor = IF(
    (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='oj_submission' AND index_name='idx_submission_rejudge_cursor')=0,
    'CREATE INDEX idx_submission_rejudge_cursor ON oj_submission(contest_id,problem_id,id)', 'SELECT 1');
PREPARE stmt_submission_rejudge_cursor FROM @ddl_submission_rejudge_cursor;
EXECUTE stmt_submission_rejudge_cursor;
DEALLOCATE PREPARE stmt_submission_rejudge_cursor;

-- Fixed capture generation closes the cross-service capture/admission race.
SET @ddl_problem_evaluation_change_sequence = IF(
    (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='oj_problem' AND column_name='evaluation_change_sequence')=0,
    'ALTER TABLE oj_problem ADD COLUMN evaluation_change_sequence BIGINT NOT NULL DEFAULT 0','SELECT 1');
PREPARE stmt_problem_evaluation_change_sequence FROM @ddl_problem_evaluation_change_sequence;
EXECUTE stmt_problem_evaluation_change_sequence;
DEALLOCATE PREPARE stmt_problem_evaluation_change_sequence;
