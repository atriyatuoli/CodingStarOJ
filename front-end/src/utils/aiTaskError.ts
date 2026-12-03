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
  if (code?.startsWith('AI:')) {
    const [, stage, rule] = code.split(':');
    const stages: Record<string, string> = {
      problem_draft: '生成题面', statement_samples: '完善样例', solution_plan: '设计算法',
      correctness_evidence: '检验正确性', validator: '生成校验器', primary_solutions: '生成标程',
      independent_solutions: '生成独立解', test_plan: '生成测试数据', review: '审核候选题目',
      repair: '修复题目', package: '组装题包',
    };
    const rules: Record<string, string> = {
      DUPLICATE_INPUT: '测试输入与样例或其他测试重复', INVALID_OUTPUT: '生成内容未通过格式或规则校验',
      REVIEW_REJECTED: '候选题目未通过独立审核', PROVIDER_5XX: '模型服务返回了服务器错误',
    };
    if (Object.prototype.hasOwnProperty.call(stages, stage) && Object.prototype.hasOwnProperty.call(rules, rule)) {
      return `${stages[stage]}时，${rules[rule]}。模型调用可能已计费，系统已停止自动重试。`;
    }
    return messages.MODEL_RESULT_UNCERTAIN;
  }
  return code ? messages[code] || code : '';
}
