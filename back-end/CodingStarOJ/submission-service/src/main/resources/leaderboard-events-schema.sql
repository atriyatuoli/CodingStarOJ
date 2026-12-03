-- Submission-owned, append-only scoring facts and a rollback-safe per-contest sequence.
CREATE TABLE IF NOT EXISTS oj_leaderboard_stream (
    contest_id BIGINT PRIMARY KEY,
    epoch VARCHAR(36) NOT NULL,
    last_sequence BIGINT NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS oj_leaderboard_event (
    contest_id BIGINT NOT NULL,
    sequence_no BIGINT NOT NULL,
    event_id VARCHAR(36) NOT NULL UNIQUE,
    epoch VARCHAR(36) NOT NULL,
    submission_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    problem_id BIGINT NOT NULL,
    evaluation_round BIGINT NOT NULL,
    status VARCHAR(32) NOT NULL,
    verdict VARCHAR(64) NOT NULL,
    score BIGINT,
    created_at DATETIME(6) NOT NULL,
    evaluation_pending TINYINT(1) NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    published_at DATETIME(6),
    publish_owner VARCHAR(36),
    publish_until DATETIME(6),
    next_publish_at DATETIME(6) NOT NULL,
    publish_attempts INT NOT NULL DEFAULT 0,
    PRIMARY KEY (contest_id,sequence_no),
    INDEX idx_leaderboard_fact (contest_id,submission_id,sequence_no),
    INDEX idx_leaderboard_publish (published_at,next_publish_at,publish_until)
);
