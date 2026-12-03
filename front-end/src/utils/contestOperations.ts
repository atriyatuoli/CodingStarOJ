import type { ContestOperation } from '../types';

export function contestOperationPending(operation?: ContestOperation | null) {
  return Boolean(operation && operation.state !== 'APPLIED' && operation.state !== 'FAILED');
}

export function contestOperationMessage(operation?: ContestOperation | null) {
  if (!operation) return '';
  const reasons: Record<string, string> = {
    CONTEST_PROBLEM_NOT_READY: '赛题未就绪，请检查发布状态、标程与隐藏测试点。',
    CONTEST_START_TIME_ELAPSED: '开始时间已到，请调整竞赛窗口后重新发布。',
    CONTEST_ALREADY_STARTED: '竞赛已经开始，无法取消。',
    END_AT_NOT_EXTENDABLE: '竞赛已结束，无法再延长窗口。',
    CONTEST_CHANGED: '竞赛内容已变化，请刷新后重试。',
    DEPENDENCY_UNAVAILABLE: '相关服务暂不可用，恢复后会自动继续。'
  };
  const reason = operation.error ? reasons[operation.error] ?? '协调暂未完成，请稍后刷新。' : '';
  if (operation.state === 'FAILED') return `操作失败，变更未生效。${reason}`;
  if (operation.state === 'APPLIED') return '变更已生效。';
  if (operation.effective) return `变更已生效，正在确认。${reason}`;
  if (operation.state === 'ABORTING') return `操作正在回退，变更未生效。${reason}`;
  return `已受理，正在处理，变更尚未生效。${reason}`;
}
