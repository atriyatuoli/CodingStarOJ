-- OFFLINE ONLY, run after a private backup and before enabling the new writers.
-- Repeated execution also reconciles increments made by the baseline writer after rollback.
-- Business rows and existing events are never overwritten. The temporary table is connection-local.
START TRANSACTION;
CREATE TEMPORARY TABLE leaderboard_seed AS
SELECT f.* FROM (
  SELECT raw.submission_id,raw.contest_id,raw.user_id,raw.problem_id,raw.evaluation_round,raw.created_at,
    raw.evaluation_pending,CASE WHEN raw.evaluation_pending THEN 'QUEUED' ELSE raw.status END AS status,
    CASE WHEN raw.evaluation_pending THEN 'PENDING' ELSE raw.verdict END AS verdict,
    CASE WHEN raw.evaluation_pending THEN NULL ELSE raw.score END AS score
  FROM (
    SELECT s.id AS submission_id,s.contest_id,s.user_id,s.problem_id,s.rejudge_round AS evaluation_round,
      s.status,s.verdict,s.score,s.created_at,
      (s.status IN ('WAITING_REJUDGE','WAITING_DISPATCH','RETRY_PENDING','QUEUED','COMPILING','RUNNING')
        OR s.verdict='PENDING' OR EXISTS(SELECT 1 FROM oj_judge_task t WHERE t.submission_id=s.id
          AND t.evaluation_round=s.rejudge_round AND t.state IN ('WAITING_DISPATCH','READY','RUNNING','RETRY_WAIT')))
        AS evaluation_pending
    FROM oj_submission s WHERE s.contest_id IS NOT NULL AND s.test_submission=0
  ) raw
) f LEFT JOIN oj_leaderboard_event e ON e.contest_id=f.contest_id AND e.submission_id=f.submission_id
  AND e.sequence_no=(SELECT MAX(l.sequence_no) FROM oj_leaderboard_event l
    WHERE l.contest_id=f.contest_id AND l.submission_id=f.submission_id)
WHERE e.event_id IS NULL OR e.evaluation_round<>f.evaluation_round OR e.user_id<>f.user_id
  OR e.problem_id<>f.problem_id OR e.created_at<>f.created_at OR e.evaluation_pending<>f.evaluation_pending
  -- Compare the complete enum bytes across tables with different inherited collations.
  OR CAST(e.status AS BINARY(32))<>CAST(f.status AS BINARY(32))
  OR CAST(e.verdict AS BINARY(64))<>CAST(f.verdict AS BINARY(64)) OR NOT (e.score <=> f.score);
INSERT INTO oj_leaderboard_stream(contest_id,epoch,last_sequence)
SELECT DISTINCT contest_id,UUID(),0 FROM leaderboard_seed
ON DUPLICATE KEY UPDATE contest_id=oj_leaderboard_stream.contest_id;
INSERT INTO oj_leaderboard_event(contest_id,sequence_no,event_id,epoch,submission_id,user_id,problem_id,
  evaluation_round,status,verdict,score,created_at,evaluation_pending,occurred_at,next_publish_at)
SELECT f.contest_id,st.last_sequence+ROW_NUMBER() OVER(PARTITION BY f.contest_id ORDER BY f.created_at,f.submission_id),
  UUID(),st.epoch,f.submission_id,f.user_id,f.problem_id,f.evaluation_round,f.status,f.verdict,f.score,f.created_at,
  f.evaluation_pending,UTC_TIMESTAMP(6),CURRENT_TIMESTAMP(6)
FROM leaderboard_seed f JOIN oj_leaderboard_stream st ON st.contest_id=f.contest_id;
UPDATE oj_leaderboard_stream st SET last_sequence=(SELECT COALESCE(MAX(sequence_no),0)
  FROM oj_leaderboard_event e WHERE e.contest_id=st.contest_id);
COMMIT;
DROP TEMPORARY TABLE leaderboard_seed;
