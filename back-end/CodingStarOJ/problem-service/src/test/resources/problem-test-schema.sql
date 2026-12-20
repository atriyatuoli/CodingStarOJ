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
    tag_codes TEXT,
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
    UNIQUE KEY uk_ai_generation_user_idempotency (user_id, idempotency_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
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
CREATE TABLE IF NOT EXISTS oj_problem_evaluation (
    evaluation_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    problem_id BIGINT NOT NULL,
    data_json LONGTEXT NOT NULL,
    created_at DATETIME NOT NULL,
    KEY idx_problem_evaluation (problem_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Problem-owned durable command head and conservative use reservations.
CREATE TABLE IF NOT EXISTS oj_problem_contest_operation (
    contest_id BIGINT PRIMARY KEY,
    operation_id VARCHAR(36) NOT NULL,
    change_version BIGINT NOT NULL,
    payload_json TEXT NOT NULL,
    state VARCHAR(20) NOT NULL,
    last_error VARCHAR(64),
    updated_at DATETIME(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS oj_problem_contest_use (
    contest_id BIGINT NOT NULL,
    problem_id BIGINT NOT NULL,
    operation_id VARCHAR(36) NOT NULL,
    state VARCHAR(20) NOT NULL,
    contest_status VARCHAR(20) NOT NULL,
    end_at DATETIME(6) NOT NULL,
    problems_public TINYINT(1) NOT NULL,
    PRIMARY KEY (contest_id,problem_id,operation_id),
    KEY idx_problem_contest_use (problem_id,state)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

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

INSERT INTO oj_knowledge_tag(code,category,display_name,active,created_at,updated_at)
VALUES ('array','DATA_STRUCTURE','Array',true,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP);
