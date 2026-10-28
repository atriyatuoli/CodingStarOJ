-- Run offline after stopping all old AI workers. This table belongs only to oj-problem.
CREATE TABLE IF NOT EXISTS oj_ai_task (
    id VARCHAR(64) PRIMARY KEY,
    kind VARCHAR(16) NOT NULL,
    state VARCHAR(24) NOT NULL,
    dispatch_state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    dispatch_attempts INT NOT NULL DEFAULT 0,
    dispatch_owner VARCHAR(36),
    dispatch_until DATETIME(6),
    next_dispatch_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    attempts INT NOT NULL DEFAULT 0,
    owner VARCHAR(36),
    lease_until DATETIME(6),
    fencing_token BIGINT NOT NULL DEFAULT 0,
    call_started TINYINT(1) NOT NULL DEFAULT 0,
    call_in_flight TINYINT(1) NOT NULL DEFAULT 0,
    call_stage VARCHAR(32),
    next_attempt_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    last_error VARCHAR(64),
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY idx_ai_dispatch (dispatch_state,next_dispatch_at,dispatch_until),
    KEY idx_ai_claim (state,next_attempt_at,lease_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO oj_ai_task(id,kind,state,dispatch_state)
VALUES ('admission','CONTROL','CONTROL','DONE');
