-- Demo accounts. Passwords: student -> student123, teacher -> teacher123.
-- Hashes are PBKDF2-HMAC-SHA256 in the format produced by com.example.common.auth.PasswordHasher.
-- Change these before any non-local deployment.
--
-- Keyed on the username unique index rather than a hardcoded id: data.sql runs on every start
-- (spring.sql.init.mode=always), and a fixed id would collide with the pre-existing 'demo' row
-- on an already-initialised database, silently skipping the insert.
INSERT IGNORE INTO oj_user (username, nickname, password_hash, role, created_at, updated_at)
VALUES
('student', '示例学生', 'pbkdf2_sha256$120000$T9FPZolvD9LltalRW8KuEg==$216KOxx7MxTYk2lC5guIAxUnCvmg4tFzubKijoPxPPY=', 'STUDENT', NOW(), NOW()),
('teacher', '示例教师', 'pbkdf2_sha256$120000$tuGecQ/1/VJ2JNFYe2zyHw==$izMmv+nzJBpO7Y+mX0Jfm5smasaaQ3Mzum2tsKKLh/0=', 'TEACHER', NOW(), NOW());

-- Databases seeded before roles existed carry role='USER'/'ADMIN', which UserRole.from() rejects.
-- Map them onto the new roles so those rows stay usable. The legacy 'demo' row keeps its NULL
-- password_hash and therefore still cannot be logged into.
UPDATE oj_user SET role = 'STUDENT' WHERE role = 'USER';
UPDATE oj_user SET role = 'TEACHER' WHERE role = 'ADMIN';

INSERT IGNORE INTO oj_problem (id, problem_key, title, description, input_description, output_description, sample_input, sample_output, constraints_text, time_limit_ms, memory_limit_mb, supported_languages, publication_status, created_at, updated_at)
VALUES (1, 'a-plus-b', 'A + B Problem', 'Given two integers a and b, output their sum.', 'The input contains two integers a and b separated by whitespace.', 'Output one integer, the sum of a and b.', '1 2\n', '3\n', '-1000000000 <= a, b <= 1000000000', 1000, 256, 'JAVA21,CPP17', 'PUBLISHED', NOW(), NOW());

INSERT IGNORE INTO oj_problem_solution (problem_id, language, source_code, version, active, created_at, updated_at)
VALUES
(1, 'JAVA21', 'import java.util.*;\n\npublic class Main {\n    public static void main(String[] args) {\n        Scanner scanner = new Scanner(System.in);\n        long a = scanner.nextLong();\n        long b = scanner.nextLong();\n        System.out.println(a + b);\n    }\n}\n', 1, 1, NOW(), NOW()),
(1, 'CPP17', '#include <bits/stdc++.h>\nusing namespace std;\n\nint main() {\n    long long a, b;\n    cin >> a >> b;\n    cout << a + b << endl;\n    return 0;\n}\n', 1, 1, NOW(), NOW());

-- The bundled demo problem may already exist in a database created before
-- publication_status was introduced.  Keep that seed problem visible after
-- the idempotent startup scripts run, without changing any other problem.
UPDATE oj_problem p
SET p.publication_status = 'PUBLISHED'
WHERE p.problem_key = 'a-plus-b'
  AND p.archived = 0
  AND p.publication_status = 'DRAFT'
  AND EXISTS (
      SELECT 1
      FROM oj_problem_solution s
      WHERE s.problem_id = p.id
        AND s.active = 1
  );

INSERT IGNORE INTO oj_test_case (problem_id, case_index, input_data, expected_output, sample, created_at)
VALUES
(1, 1, '1 2\n', '3\n', 1, NOW()),
(1, 2, '100 200\n', '300\n', 0, NOW()),
(1, 3, '-5 8\n', '3\n', 0, NOW());
