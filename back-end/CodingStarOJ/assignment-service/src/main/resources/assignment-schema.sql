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

CREATE TABLE IF NOT EXISTS oj_coach_assignment_audit (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, assignment_id BIGINT NOT NULL,
    teacher_id BIGINT NOT NULL, operation VARCHAR(10) NOT NULL, recorded_at BIGINT NOT NULL,
    starts_at BIGINT NOT NULL, ends_at BIGINT NOT NULL, students TEXT NOT NULL, problems TEXT NOT NULL
);
