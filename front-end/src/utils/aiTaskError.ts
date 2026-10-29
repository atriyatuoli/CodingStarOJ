export function aiTaskError(code: string | null | undefined): string {
  const messages: Record<string, string> = {
    MODEL_RESULT_UNCERTAIN: '模型请求可能已执行或计费，本次结果尚未确认，系统已停止自动重试。请核对后决定是否手动重试。',
    DEADLINE_EXCEEDED: '任务总期限已用尽，系统已停止继续派发、生成或修复。',
    AI_STAGE_BUDGET_EXHAUSTED: '本轮生成或修复调用次数已耗尽，未自动发布候选。',
    AGENT_CAPACITY: 'AI 服务暂时繁忙，任务已保存，正在等待资源。',
    CAPACITY_REJECTED: 'AI 服务资源不足，本次任务已停止。请稍后重新发起。',
    SAFE_RECOVERY_EXHAUSTED: '任务多次恢复失败，已停止执行，请稍后重新发起。',
    AI_TASK_FAILED: '任务未通过生成或校验，未自动发布，请检查后重新发起。',
  };
  return code ? messages[code] || code : '';
}
