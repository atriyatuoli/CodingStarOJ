SELECT e.task_id, t.action, t.status, e.protocol, e.basis, e.reason, e.model,
       e.input_tokens, e.output_tokens, e.reserved_micro, e.actual_micro, e.effective,
       e.finished_at - e.started_at AS duration_ms,
       m.access_ms, m.execution_ms, m.delivery_ms, m.run_outcome
FROM oj_coach_execution e JOIN oj_coach_task t ON e.task_id=t.id
LEFT JOIN oj_coach_task_metric m ON e.task_id=m.task_id
ORDER BY COALESCE(e.finished_at, e.started_at), e.task_id;
