import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import ts from 'typescript';

const source = await readFile(new URL('../src/utils/leaderboardSync.ts', import.meta.url), 'utf8');
const compiled = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 }
}).outputText;
const { leaderboardPresentation } = await import(`data:text/javascript;base64,${Buffer.from(compiled).toString('base64')}`);

test('an ended leaderboard proves final and keeps revalidating for late admission or teacher retry', () => {
  const board = { phase: 'ENDED', stable: false, synchronizing: true,
    sync: { status: 'CATCHING_UP', appliedSequence: 5, sourceSequence: 9, lagEvents: 4, pendingCount: 2, rejudgePending: 1 } };
  const pending = leaderboardPresentation(board, false);
  assert.equal(pending.isFinal, false);
  assert.equal(pending.shouldPoll, true);
  assert.match(pending.message, /4/);
  assert.match(pending.message, /2/);
  board.stable = true;
  board.synchronizing = false;
  board.sync = { ...board.sync, status: 'UP_TO_DATE', appliedSequence: 9, lagEvents: 0, pendingCount: 0, rejudgePending: 0 };
  assert.equal(leaderboardPresentation(board, false).isFinal, true);
  assert.equal(leaderboardPresentation(board, false).shouldPoll, true);
  assert.equal(leaderboardPresentation(board, true).isFinal, false);
  assert.equal(leaderboardPresentation(board, true).shouldPoll, true);
  assert.equal(leaderboardPresentation({ phase: 'ENDED', stable: true }, false).isFinal, false);
});

test('unavailable and rebuilding results keep refreshing and explain their state', () => {
  for (const status of ['UNAVAILABLE', 'REBUILDING']) {
    const result = leaderboardPresentation({ phase: 'ENDED', stable: false, sync: { status } }, false);
    assert.equal(result.shouldPoll, true);
    assert.equal(result.isFinal, false);
    assert.match(result.message, /自动刷新/);
  }
});
