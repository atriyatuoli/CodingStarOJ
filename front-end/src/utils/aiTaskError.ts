export function aiTaskError(code: string | null | undefined): string {
  const messages: Record<string, string> = {
    MODEL_RESULT_UNCERTAIN: '模型请求可能已执行，本次结果尚未确认，系统已停止自动重试。请核对后再发起新任务。',
    AGENT_CAPACITY: 'AI 服务暂时繁忙，任务已保存，正在等待资源。',
    CAPACITY_REJECTED: 'AI 服务资源不足，本次任务已停止。请稍后重新发起。',
    SAFE_RECOVERY_EXHAUSTED: '任务多次恢复失败，已停止执行，请稍后重新发起。',
    AI_TASK_FAILED: '任务未通过生成或校验，未自动发布，请检查后重新发起。',
  };
  return code ? messages[code] || code : '';
}
