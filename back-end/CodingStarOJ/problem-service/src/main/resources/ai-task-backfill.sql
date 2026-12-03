-- OFFLINE ONLY: every old AI worker must be stopped before importing its task rows.
-- An old QUEUED row has not reached the Agent. An old working row has no reliable call boundary.
START TRANSACTION;
INSERT IGNORE INTO oj_ai_task(id,kind,state,dispatch_state,call_started,call_in_flight,last_error,created_at)
SELECT id,'INPUT',CASE WHEN status='QUEUED' THEN 'WAITING_DISPATCH' ELSE 'UNCERTAIN' END,
       CASE WHEN status='QUEUED' THEN 'PENDING' ELSE 'DONE' END,
       status<>'QUEUED',status<>'QUEUED',CASE WHEN status='QUEUED' THEN NULL ELSE 'MODEL_RESULT_UNCERTAIN' END,created_at
FROM oj_ai_test_generation WHERE status IN ('QUEUED','GENERATING','VALIDATING','EXECUTING');
INSERT IGNORE INTO oj_ai_task(id,kind,state,dispatch_state,call_started,call_in_flight,last_error,created_at)
SELECT id,'PROBLEM',CASE WHEN status='QUEUED' THEN 'WAITING_DISPATCH' ELSE 'UNCERTAIN' END,
       CASE WHEN status='QUEUED' THEN 'PENDING' ELSE 'DONE' END,
       status<>'QUEUED',status<>'QUEUED',CASE WHEN status='QUEUED' THEN NULL ELSE 'MODEL_RESULT_UNCERTAIN' END,created_at
FROM oj_ai_problem_generation WHERE status IN ('QUEUED','GENERATING','VALIDATING');
UPDATE oj_ai_test_generation g JOIN oj_ai_task t ON t.id=g.id AND t.kind='INPUT'
SET g.status='UNCERTAIN',g.stage='UNCERTAIN',g.error_message='MODEL_RESULT_UNCERTAIN',g.finished_at=CURRENT_TIMESTAMP(6)
WHERE t.state='UNCERTAIN' AND g.status IN ('GENERATING','VALIDATING','EXECUTING');
UPDATE oj_ai_problem_generation g JOIN oj_ai_task t ON t.id=g.id AND t.kind='PROBLEM'
SET g.status='UNCERTAIN',g.stage='UNCERTAIN',g.error_message='MODEL_RESULT_UNCERTAIN',g.finished_at=CURRENT_TIMESTAMP(6),
    g.lease_owner=NULL,g.lease_until=NULL
WHERE t.state='UNCERTAIN' AND g.status IN ('GENERATING','VALIDATING');
UPDATE oj_ai_test_generation g JOIN oj_ai_task t ON t.id=g.id AND t.kind='INPUT'
SET g.stage='WAITING_DISPATCH' WHERE g.status='QUEUED' AND t.state='WAITING_DISPATCH';
UPDATE oj_ai_problem_generation g JOIN oj_ai_task t ON t.id=g.id AND t.kind='PROBLEM'
SET g.stage='WAITING_DISPATCH' WHERE g.status='QUEUED' AND t.state='WAITING_DISPATCH';
COMMIT;
