-- Offline upgrade: preserve old outcomes and never reset a live deadline or an existing retry chain.
INSERT IGNORE INTO oj_ai_task(id,kind,state,dispatch_state,call_started,call_in_flight)
SELECT id,'INPUT','UNCERTAIN','DONE',1,1 FROM oj_ai_test_generation WHERE status='UNCERTAIN';
INSERT IGNORE INTO oj_ai_task(id,kind,state,dispatch_state,call_started,call_in_flight)
SELECT id,'PROBLEM','UNCERTAIN','DONE',1,1 FROM oj_ai_problem_generation WHERE status='UNCERTAIN';
UPDATE oj_ai_task t JOIN oj_ai_test_generation g ON t.id=g.id AND t.kind='INPUT'
SET t.user_id=COALESCE(t.user_id,g.user_id);
UPDATE oj_ai_task t JOIN oj_ai_problem_generation g ON t.id=g.id AND t.kind='PROBLEM'
SET t.user_id=COALESCE(t.user_id,g.user_id);
UPDATE oj_ai_task SET root_id=COALESCE(root_id,id),
    deadline_at=COALESCE(deadline_at,TIMESTAMPADD(SECOND,1800,created_at)) WHERE kind<>'CONTROL';
