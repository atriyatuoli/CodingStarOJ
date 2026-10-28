import type { Leaderboard } from '../types';

/** A final proof can be invalidated by late admission or teacher retry, so ended boards keep revalidating. */
export function leaderboardPresentation(board: Pick<Leaderboard, 'phase' | 'stable' | 'synchronizing' | 'sync'> | null, refreshFailed: boolean) {
  const sync = board?.sync;
  const isFinal = !refreshFailed && board?.phase === 'ENDED' && board.stable === true && board.synchronizing !== true
    && sync?.status === 'UP_TO_DATE' && Number.isSafeInteger(sync.sourceSequence)
    && sync.sourceSequence === sync.appliedSequence && sync.lagEvents === 0
    && sync.pendingCount === 0 && sync.rejudgePending === 0;
  let message = '';
  if (refreshFailed) message = '刷新失败，保留最近一次榜单；正在自动刷新，等待重新确认同步状态。';
  else if (sync?.status === 'UNAVAILABLE') message = '同步暂不可用，保留最近一次榜单；正在自动刷新。';
  else if (sync?.status === 'REBUILDING') message = `榜单正在重建，已回放 ${sync.appliedSequence ?? 0} 个事件；正在自动刷新。`;
  else if (sync?.status === 'CATCHING_UP') message = `榜单追赶中：尚差 ${sync.lagEvents ?? '未知'} 个事件，待评测 ${sync.pendingCount ?? '未知'}，重测协调 ${sync.rejudgePending ?? '未知'}；正在自动刷新。`;
  else if (board?.synchronizing || (sync?.pendingCount ?? 0) > 0) message = `评测与重测仍在处理：待评测 ${sync?.pendingCount ?? '未知'}，重测协调 ${sync?.rejudgePending ?? '未知'}；正在自动刷新。`;
  else if (board?.phase === 'ENDED' && !isFinal) message = '同步依据尚未完整，当前榜单尚非最终结果；正在自动刷新。';
  return { isFinal, shouldPoll: board?.phase !== 'CANCELLED', message };
}
