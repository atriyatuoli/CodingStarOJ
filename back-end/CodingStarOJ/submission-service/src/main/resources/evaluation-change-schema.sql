-- Submission-owned fixed-version preparation and durable rejudge membership.
CREATE TABLE IF NOT EXISTS oj_submission_evaluation_change (
    id VARCHAR(36) PRIMARY KEY,
    contest_id BIGINT NOT NULL,
    problem_id BIGINT NOT NULL,
    change_sequence BIGINT NOT NULL,
    command_json TEXT NOT NULL,
    state VARCHAR(20) NOT NULL,
    cursor_submission_id BIGINT NOT NULL DEFAULT 0,
    last_submission_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_submission_evaluation_change (contest_id,problem_id,change_sequence)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS oj_submission_evaluation_member (
    request_id VARCHAR(36) NOT NULL,
    submission_id BIGINT NOT NULL,
    evaluation_round BIGINT NOT NULL,
    PRIMARY KEY (request_id,submission_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
