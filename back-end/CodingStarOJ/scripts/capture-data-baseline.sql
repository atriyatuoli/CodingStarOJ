-- Run from the repository root with the existing mysql client; save output under .runtime/.
-- This transaction reads business tables without initializing or changing them.
SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ;
START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;

SELECT 'table_name' AS table_name, 'row_count' AS row_count, 'min_key' AS min_key,
       'max_key' AS max_key, 'key_checksum' AS key_checksum
UNION ALL
SELECT 'oj_user', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_user
UNION ALL SELECT 'oj_problem', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_problem
UNION ALL SELECT 'oj_knowledge_tag', COUNT(*), MIN(code), MAX(code), BIT_XOR(CRC32(code)) FROM oj_knowledge_tag
UNION ALL SELECT 'oj_problem_tag', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_problem_tag
UNION ALL SELECT 'oj_problem_favorite', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_problem_favorite
UNION ALL SELECT 'oj_problem_solution', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_problem_solution
UNION ALL SELECT 'oj_test_case', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_test_case
UNION ALL SELECT 'oj_ai_problem_generation', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_ai_problem_generation
UNION ALL SELECT 'oj_ai_test_generation', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_ai_test_generation
UNION ALL SELECT 'oj_ai_test_input_candidate', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_ai_test_input_candidate
UNION ALL SELECT 'oj_ai_generation_call', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_ai_generation_call
UNION ALL SELECT 'oj_submission', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_submission
UNION ALL SELECT 'oj_submission_case', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_submission_case
UNION ALL SELECT 'oj_contest', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_contest
UNION ALL SELECT 'oj_contest_problem', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_contest_problem
UNION ALL SELECT 'oj_contest_registration', COUNT(*), MIN(id), MAX(id), BIT_XOR(CRC32(id)) FROM oj_contest_registration;

SELECT 'relationship' AS relationship, 'orphan_count' AS orphan_count
UNION ALL
SELECT 'submission_user', COUNT(*) FROM oj_submission s LEFT JOIN oj_user u ON u.id = s.user_id WHERE u.id IS NULL
UNION ALL SELECT 'submission_problem', COUNT(*) FROM oj_submission s LEFT JOIN oj_problem p ON p.id = s.problem_id WHERE p.id IS NULL
UNION ALL SELECT 'submission_contest', COUNT(*) FROM oj_submission s LEFT JOIN oj_contest c ON c.id = s.contest_id WHERE s.contest_id IS NOT NULL AND c.id IS NULL
UNION ALL SELECT 'submission_case', COUNT(*) FROM oj_submission_case sc LEFT JOIN oj_submission s ON s.id = sc.submission_id WHERE s.id IS NULL
UNION ALL SELECT 'contest_problem', COUNT(*) FROM oj_contest_problem cp LEFT JOIN oj_problem p ON p.id = cp.problem_id LEFT JOIN oj_contest c ON c.id = cp.contest_id WHERE p.id IS NULL OR c.id IS NULL
UNION ALL SELECT 'contest_registration', COUNT(*) FROM oj_contest_registration cr LEFT JOIN oj_contest c ON c.id = cr.contest_id LEFT JOIN oj_user u ON u.id = cr.user_id WHERE c.id IS NULL OR u.id IS NULL
UNION ALL SELECT 'test_case_problem', COUNT(*) FROM oj_test_case tc LEFT JOIN oj_problem p ON p.id = tc.problem_id WHERE p.id IS NULL;

COMMIT;
