# AI Test Case Workflow Checkpoint

Checkpoint date: 2026-08-14 (Asia/Shanghai)

## User Constraints

- Work only in the main thread. Do not start or use subagents.
- The Java backend, database, judge sandbox, and real LLM service are not running.
- Do not edit generated `node_modules`, `dist`, or Maven `target` content.
- Do not use destructive Git commands or revert unrelated user changes.

## Objective

Replace single-prompt AI test input generation with a bounded closed-loop workflow that returns only inputs which satisfy the requested categories and structural requirements:

```text
Planner
-> Generator
-> deterministic validation and dedupe
-> independent Reviewer
-> up to two Repair + validation + Reviewer rounds
-> Java L1/L2 validation
-> active reference solution execution and multi-solution agreement
-> teacher review and promote
```

## Completed Baseline

Python workflow and LLM client:

- Planner, Generator, Reviewer, and Repair use separate prompts and payload projections.
- Existing input hashes stay local to deterministic dedupe and are excluded from all LLM prompts and workflow audit data.
- Planner coverage targets and guidance flow into Reviewer and Repair.
- Reviewer receives no total-count quota; Repair receives only current category deficits.
- Repair instructions are generated from a fixed rejection-code map.
- Reviewer indices must map every candidate exactly once; unknown rejection codes fail closed.
- The workflow shares one monotonic deadline and model/stage call budget.
- The model cannot return `expectedOutput`.
- Provider attempts are audited as bounded categorical records; a 2xx response that fails JSON/Schema validation is reclassified as `SCHEMA_ERROR` without increasing `modelCalls`.
- Java-style line ending, trailing whitespace, UTF-8, token, float, no-stdin, and duplicate-input checks are covered.

Java backend and frontend:

- Java validates workflow metadata, prompt versions, call budgets, stage counts, candidate counts, rejection counts, and `COMPLETED`/`PARTIAL` semantics.
- Java repeats L1/L2 validation, runs active reference solutions, requires multi-solution agreement, and only marks candidates `READY` when authoritative checks pass.
- Save, teacher review, and promote are separated; only reviewed `READY` candidates can be promoted.
- Generation IDs and idempotency keys survive frontend reloads; polling retries only temporary failures.

## Changes Made In This Checkpoint

- Added bounded nested `InputSpec` structure validation in `agent/codingstar_agent/schemas.py`:
  - at most 64 line rules;
  - at most 64 token rules per line;
  - at most 512 token rules total;
  - at most 64 semantic rules and assumptions;
  - Java-compatible 32-bit limits for `maxBytes` and `maxTotalTokens`;
  - Java-compatible 64-bit limits for token bounds;
  - bounded risk and planner guidance arrays.
- Added matching JSON Schema limits in `agent/codingstar_agent/llm_client.py`.
- Aligned Python required-empty-input handling with the Java validator: an empty string gets `EMPTY_INPUT`, while whitespace-only input is structurally tokenized and rejected according to the line rule.
- Added matching limits and strict field/range validation in Java `InputSpec` and `AiTestCaseAgentClient`.
- Added Python and Java regression tests for excessive nested `InputSpec` structures and whitespace-only required input.
- Added provider-attempt contract documentation to `agent/README.md` and the Chinese implementation log, including `SCHEMA_ERROR` and the bounded `InputSpec` contract.

## Verification Status

Latest verification on 2026-08-14:

- Python `python -m unittest discover -s tests -v`: 55 tests passed.
- Maven `mvn test`: 131 tests passed, 0 failures, 0 errors, 1 Docker live test skipped.
- Java `AiTestCaseAgentClientTests`: 22 tests passed within the full reactor run.
- Frontend `npm.cmd run build`: passed; `vue-tsc --noEmit` and the Vite production build both succeeded.

## Pending Work

1. Do not claim real E2E coverage until Python LLM credentials, Java backend, MySQL, judge sandbox, and an active reference solution are available.
2. Validate multi-reference-solution agreement, timeout, output truncation, and runtime-failure paths in a live judge environment.
3. Consider explicit Java cancellation propagation for queued/running generation tasks.
4. Measure real-model quality by prompt version: validity, duplicate rate, Repair rate, final `READY` rate, and token cost.
5. Run browser E2E after the backend is available: refresh recovery, polling interruption, per-case review, draft save, and promote.

## Recovery Commands

```powershell
cd E:\CodingStarOJ\agent
python -m unittest discover -s tests -v

cd E:\CodingStarOJ\back-end\CodingStarOJ
mvn -pl common,server -am test

cd E:\CodingStarOJ\front-end
npm.cmd run build
```

## Important Workspace Note

The repository root `E:\CodingStarOJ` is not a usable Git repository. The nested backend directory has a Git repository, but most project files are currently untracked. Use file inspection and focused tests to verify changes; do not clean or reset the worktree.
