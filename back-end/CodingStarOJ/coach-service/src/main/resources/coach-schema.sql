CREATE TABLE IF NOT EXISTS oj_coach_assignment (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    owner_id BIGINT NOT NULL,
    title VARCHAR(160) NOT NULL,
    starts_at BIGINT NOT NULL,
    ends_at BIGINT NOT NULL
);
CREATE TABLE IF NOT EXISTS oj_coach_assignment_student (
    assignment_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    username VARCHAR(128) NOT NULL,
    PRIMARY KEY (assignment_id, user_id),
    FOREIGN KEY (assignment_id) REFERENCES oj_coach_assignment(id) ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS oj_coach_assignment_problem (
    assignment_id BIGINT NOT NULL,
    problem_id BIGINT NOT NULL,
    PRIMARY KEY (assignment_id, problem_id),
    FOREIGN KEY (assignment_id) REFERENCES oj_coach_assignment(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS oj_coach_session (
    id VARCHAR(36) PRIMARY KEY,
    user_id BIGINT NOT NULL, submission_id BIGINT NOT NULL, problem_id BIGINT NOT NULL,
    evaluation_version VARCHAR(128),
    consent_disclosure TEXT NOT NULL, consent_at BIGINT NOT NULL, expires_at BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL, message TEXT, candidate_id VARCHAR(36), candidate_input TEXT,
    actual_output TEXT, expected_output TEXT, verified BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE (user_id, submission_id), INDEX (expires_at)
);
CREATE TABLE IF NOT EXISTS oj_coach_create_receipt (
    request_hash CHAR(64) PRIMARY KEY,
    session_id VARCHAR(36) NOT NULL, expires_at BIGINT NOT NULL, INDEX (expires_at)
);
CREATE TABLE IF NOT EXISTS oj_coach_task (
    id VARCHAR(36) PRIMARY KEY, session_id VARCHAR(36) NOT NULL,
    user_id BIGINT NOT NULL, submission_id BIGINT NOT NULL, request_id VARCHAR(64) NOT NULL,
    action VARCHAR(16) NOT NULL, candidate_id VARCHAR(36), status VARCHAR(16) NOT NULL,
    created_at BIGINT NOT NULL, deadline BIGINT,
    UNIQUE (session_id, request_id), INDEX (status,created_at), INDEX (user_id,created_at)
);
CREATE TABLE IF NOT EXISTS oj_coach_task_metric (
    task_id VARCHAR(36) PRIMARY KEY,
    run_outcome VARCHAR(32),
    access_ms BIGINT NOT NULL, execution_ms BIGINT NOT NULL, delivery_ms BIGINT NOT NULL,
    FOREIGN KEY (task_id) REFERENCES oj_coach_task(id) ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS oj_coach_chat (
    id CHAR(36) PRIMARY KEY, user_id BIGINT NOT NULL, problem_id BIGINT NOT NULL,
    problem_key VARCHAR(64) NOT NULL, disclosure TEXT NOT NULL, expires_at BIGINT NOT NULL,
    INDEX (user_id, expires_at), INDEX (expires_at)
);
CREATE TABLE IF NOT EXISTS oj_coach_chat_receipt (
    user_id BIGINT NOT NULL, request_id VARCHAR(64) NOT NULL, chat_id CHAR(36) NOT NULL,
    PRIMARY KEY (user_id, request_id),
    FOREIGN KEY (chat_id) REFERENCES oj_coach_chat(id) ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS oj_coach_turn (
    seq BIGINT AUTO_INCREMENT PRIMARY KEY, chat_id CHAR(36) NOT NULL, request_id VARCHAR(64) NOT NULL,
    question TEXT NOT NULL, statement_ref BOOLEAN NOT NULL, submission_id BIGINT, snippet TEXT,
    status VARCHAR(16) NOT NULL, deadline BIGINT NOT NULL, message TEXT, idea VARCHAR(64),
    goal VARCHAR(64), answer_mode VARCHAR(32), UNIQUE (chat_id, request_id), INDEX (status,seq),
    FOREIGN KEY (chat_id) REFERENCES oj_coach_chat(id) ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS oj_coach_chat_usage (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, created_at BIGINT NOT NULL,
    INDEX (created_at), INDEX (user_id,created_at)
);
CREATE TABLE IF NOT EXISTS oj_coach_lock (id INT PRIMARY KEY);
INSERT INTO oj_coach_lock (id) VALUES (1) ON DUPLICATE KEY UPDATE id=1;

CREATE TABLE IF NOT EXISTS oj_coach_assignment_audit (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, assignment_id BIGINT NOT NULL,
    teacher_id BIGINT NOT NULL, operation VARCHAR(10) NOT NULL, recorded_at BIGINT NOT NULL,
    starts_at BIGINT NOT NULL, ends_at BIGINT NOT NULL, students TEXT NOT NULL, problems TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS oj_coach_execution (
    task_id VARCHAR(36) PRIMARY KEY,
    started_at BIGINT NOT NULL, finished_at BIGINT,
    protocol VARCHAR(32) NOT NULL, basis VARCHAR(32) NOT NULL,
    reason VARCHAR(24) NOT NULL, model VARCHAR(128),
    input_tokens BIGINT, output_tokens BIGINT,
    reserved_micro BIGINT NOT NULL, actual_micro BIGINT,
    effective INT NOT NULL DEFAULT 0, answer_hash CHAR(64),
    INDEX (answer_hash),
    FOREIGN KEY (task_id) REFERENCES oj_coach_task(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS oj_coach_prediction (
    session_id VARCHAR(36) NOT NULL, candidate_id VARCHAR(36) NOT NULL,
    prediction VARCHAR(512) NOT NULL,
    PRIMARY KEY (session_id,candidate_id),
    FOREIGN KEY (session_id) REFERENCES oj_coach_session(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS oj_coach_review (
    teacher_id BIGINT NOT NULL,
    sample_id VARCHAR(100) NOT NULL,
    flipped BOOLEAN NOT NULL,
    preference VARCHAR(12),
    correction VARCHAR(1000),
    PRIMARY KEY (teacher_id, sample_id),
    INDEX idx_sample_review (sample_id, preference)
);
