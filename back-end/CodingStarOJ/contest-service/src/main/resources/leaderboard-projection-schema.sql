-- Contest-owned, reconstructable read model. No submission-owner SQL privileges are needed.
CREATE TABLE IF NOT EXISTS oj_leaderboard_checkpoint (
    contest_id BIGINT PRIMARY KEY,
    epoch VARCHAR(36),
    applied_sequence BIGINT NOT NULL DEFAULT 0,
    highest_sequence BIGINT NOT NULL DEFAULT 0,
    generation BIGINT NOT NULL DEFAULT 0,
    rebuilding TINYINT(1) NOT NULL DEFAULT 0,
    last_event_at DATETIME(6),
    source_sequence BIGINT,
    source_pending BIGINT,
    source_total BIGINT,
    source_complete TINYINT(1) NOT NULL DEFAULT 0,
    checked_at DATETIME(6),
    sync_error TINYINT(1) NOT NULL DEFAULT 0
);
-- Immutable receipts survive later rebuilds; only the reconstructable facts/Inbox are reset.
CREATE TABLE IF NOT EXISTS oj_leaderboard_rebuild (
    contest_id BIGINT NOT NULL,
    request_id VARCHAR(36) NOT NULL,
    expected_generation BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    target_sequence BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY(contest_id,request_id)
);
CREATE TABLE IF NOT EXISTS oj_leaderboard_inbox (
    contest_id BIGINT NOT NULL,
    sequence_no BIGINT NOT NULL,
    event_id VARCHAR(36) NOT NULL UNIQUE,
    payload_hash VARCHAR(64) NOT NULL,
    PRIMARY KEY(contest_id,sequence_no)
);
CREATE TABLE IF NOT EXISTS oj_leaderboard_projection (
    contest_id BIGINT NOT NULL,
    submission_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    problem_id BIGINT NOT NULL,
    evaluation_round BIGINT NOT NULL,
    sequence_no BIGINT NOT NULL,
    status VARCHAR(32) NOT NULL,
    verdict VARCHAR(64) NOT NULL,
    score BIGINT,
    created_at DATETIME(6) NOT NULL,
    evaluation_pending TINYINT(1) NOT NULL,
    PRIMARY KEY(contest_id,submission_id),
    INDEX idx_leaderboard_window(contest_id,created_at,submission_id)
);
