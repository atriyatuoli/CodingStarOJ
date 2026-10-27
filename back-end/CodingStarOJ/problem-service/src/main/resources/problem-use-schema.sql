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
