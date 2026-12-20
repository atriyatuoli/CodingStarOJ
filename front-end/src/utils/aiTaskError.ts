export function aiTaskError(code: string | null | undefined): string {
  if (code === 'AI:review:REVIEW_REJECTED') {
    return '沙箱校验已通过，独立审核仍要求修改。已达到自动修复上限，题目未发布。请查看最后一轮审核记录中的修改项。模型调用可能已计费。';
  }
  const messages: Record<string, string> = {
    DRAFT_SAMPLE_CONFLICT: '公开样例的多份程序输出不一致，无法确定正确答案。已停止，未生成正式数据。',
    DRAFT_SAMPLE_COMPILE: '公开样例核对时程序编译失败，未生成正式数据。',
    DRAFT_SAMPLE_EXECUTION: '公开样例运行异常、超限或缺少可信执行结果，未生成正式数据。',
    DRAFT_SAMPLE_OUTPUT: '公开样例输出为空、过大或包含无效字符，未采用该输出。',
    GENERATOR_COMPILE: '测试数据生成器编译失败。',
    GENERATOR_TIMEOUT: '测试数据生成器运行超时。',
    GENERATOR_MEMORY: '测试数据生成器内存超限。',
    GENERATOR_OUTPUT: '生成的输入超过单组或整题大小限制。',
    GENERATOR_RUNTIME: '测试数据生成器运行异常。',
    GENERATOR_INVALID: '生成的输入不符合题目约束或指定规模。',
    GENERATOR_DUPLICATE: '生成的输入与公开样例或其他测试重复。',
    GENERATOR_UNSTABLE: '相同种子两次生成的输入不一致。',
    GENERATOR_UNAVAILABLE: '生成测试数据的执行服务暂不可用。',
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
      correctness_evidence: '生成正确性证据', validator: '生成校验器', primary_solutions: '生成标程',
      independent_solutions: '生成独立解', test_plan: '生成测试数据', review: '审核候选题目',
      repair: '修复题目', package: '组装题包',
    };
    const rules: Record<string, string> = {
      DUPLICATE_INPUT: '测试输入与样例或其他测试重复', INVALID_OUTPUT: '生成内容未通过格式或规则校验',
      REVIEW_REJECTED: '候选题目未通过独立审核', PROVIDER_5XX: '模型服务返回了服务器错误',
      REVIEW_ISSUE_TOO_LONG: '单条审核意见超过 1,000 个字符',
      REVIEW_TARGETS_MISSING: '审核要求修改但未指定修改目标',
      REVIEW_CONFLICT: '审核结论与修改意见矛盾',
      REVIEW_INVALID: '未获得符合规则的审核结论',
    };
    if (Object.prototype.hasOwnProperty.call(stages, stage) && Object.prototype.hasOwnProperty.call(rules, rule)) {
      return `${stages[stage]}时，${rules[rule]}。模型调用可能已计费，系统已停止自动重试。`;
    }
    return messages.MODEL_RESULT_UNCERTAIN;
  }
  return code ? messages[code] || code : '';
}
