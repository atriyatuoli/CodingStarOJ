# LLM 测试用例工程化 - 实施状态与剩余项

**更新时间**：2026-08-14  
**当前状态**：闭环工作流、Java 权威门禁和前端教师审核流程已实现；真实模型与判题沙箱端到端验收仍待运行。

## 1. 已落地链路

```text
Planner
  -> Generator
  -> deterministic validation/dedupe
  -> independent Reviewer
  -> [Repair
      -> deterministic validation/dedupe
      -> independent Reviewer]，最多 2 轮
  -> Java L1/L2
  -> active 标程执行与多标程一致性检查
  -> 教师逐条审核并发布
```

- Java 对 Python 只调用 `POST /v1/test-cases/generate` 一次；没有外部 validate 端点。
- Planner、Generator、Reviewer、Repair 是独立模型调用，使用独立 system prompt、白名单 payload 和严格 JSON Schema。
- Reviewer v2 只接收题目、InputSpec、白名单质量要求、去除数量配额的 Planner 覆盖标准与 `index/category/inputData`，不接收 Generator explanation、角色消息历史、已有输入哈希或 expected output。
- Reviewer 只输出唯一、有限、机器可读的拒绝码与简短理由。其自由文本不会进入 Repair；Repair 指令由编排器根据拒绝码固定生成。
- Repair v2 继续携带 `strategy/categories/additionalRequirements` 以及 Planner 的 `focus/coveredRisks/globalGuidance`，只把 count 改为当前缺口，不会丢失首轮覆盖意图。
- 每轮 Repair 后都会再次执行确定性预检和去重；存在预检通过候选时再调用独立 Reviewer。默认最多 2 轮，完整路径最多 7 个 logical stage/provider attempt 预算。
- Python 只返回最近一次 Reviewer 明确接受的候选；没有安全候选时返回错误，有部分安全候选时返回 `PARTIAL`。
- LLM 永远不生成 `expectedOutput`；任何候选响应中出现该字段都会触发严格 Schema 拒绝。

## 2. 数据与安全边界

- Java 始终发送 `existingSummary={existingCount,inputHashes,categoryCounts}`。
- 隐藏用例原文不离开 Java；哈希必须是无前缀的 64 位 lowercase SHA-256，重复、非法或计数矛盾的摘要会被拒绝。
- `inputHashes` 进入 Python 后只存在于 deterministic dedupe 私有集合，不进入 Planner、Generator、Reviewer、Repair、workflow meta 或 Java 调用审计。
- canonicalization 固定为：CRLF/CR 转 LF，按 Java `stripTrailing()` 去除末尾空白，追加一个 LF，UTF-8 SHA-256 lowercase hex。
- Python 预检覆盖 UTF-8、全局每候选字节上限、InputSpec 可确定规则、类别配额、本批与历史哈希去重。
- Java 会重新执行 UTF-8、字节限制、去重和 InputSpec L2；L2 违规标记 `SPEC_VIOLATION`，不进入标程。
- Java 只在 active 标程执行成功且多标程输出一致时写入 expected output 并标记 `READY`。
- InputSpec 的结构边界在 Python Schema、Python 运行时校验和 Java 端保持一致：最多 64 行、每行 64 个 token 规则、总计 512 个 token 规则、64 条 semanticRules；`maxBytes/maxTotalTokens` 使用 Java `int` 范围，token 边界使用 Java `long` 范围。InputSpec 提取响应中的 assumptions 最多 64 条，单条最多 500 字符。

## 3. 预算、协议与任务状态

- Python 共享 monotonic 绝对 deadline，默认 `120s`；Java agent HTTP timeout 默认 `135s`。
- `maxRepairRounds` 只能为 `0..2`，默认 `2`；stage/model 调用预算为 `3 + 2 * maxRepairRounds`，默认最多 7。
- 网络错误、429、5xx 可在共享预算内有限重试；普通 400 不重试；structured-output 只在服务商明确不支持时 fallback。
- `_meta.workflow` 当前严格字段为：
  - `version`、`status`、`maxRepairRounds`、`repairRounds`；
  - `maxStageCalls`、`stageCalls`、`maxModelCalls`、`modelCalls`；
  - `stageCallCounts`、`promptVersions`；
  - `attempts`：长度必须等于 `modelCalls`，每项只包含 `stage`、`kind`、`outcome`、`httpStatus`；`SCHEMA_ERROR` 表示 2xx 响应通过传输但未通过 JSON/Schema 校验；
  - `generatedCount`、`localAcceptedCount`、`reviewedCount`、`approvedCount`；
  - `rejectedCount`、`rejectionReasons`；
  - `truncated`、`deadlineReached`、`callLimitReached`、`workflowFailure`。
- Java 严格验证未知字段、版本、轮数、调用预算、阶段计数、attempt 分类及 HTTP 状态码、候选计数、拒绝统计和 `COMPLETED/PARTIAL` 语义。
- Python `PARTIAL` 会显式传播到 Java；即使候选数量刚好达到目标，Java 也不会把异常结束的工作流标成 `SUCCEEDED`。
- Java 最终仍按 `READY` 数量决定 `SUCCEEDED`、`PARTIAL_SUCCESS` 或 `FAILED`。

## 4. 审计现状

当前成功 generate 调用的 Java 审计保存：

- 固定 stage 标签；
- 经严格验证的 workflow 聚合统计和 prompt 版本；
- 每个 provider attempt 的 stage、调用类型和分类结果；
- token 统计；
- Java 本机实测总耗时；
- 返回候选数量。

attempt 审计只允许 `HTTP_2XX`、`HTTP_429`、`HTTP_5XX`、`HTTP_ERROR`、`TIMEOUT`、`NETWORK_ERROR`、`RESPONSE_TOO_LARGE`、`REQUEST_ERROR`、`REQUEST_ENCODING_ERROR` 和 `SCHEMA_ERROR` 等分类；HTTP 分类才带状态码，其他分类的状态码为 `null`。审计不保存 generate 请求体、`existingSummary`、测试输入哈希、候选输入原文、prompt、响应正文或异常原文。InputSpec 提取调用仍保存其非隐藏响应，便于缓存与问题定位。

## 5. 已完成自动化验证

- Python：Schema、四角色隔离、Reviewer index 映射、两轮 Repair、deadline、调用预算、structured-output fallback、哈希隔离、UTF-8、字节/token/浮点边界、no-stdin、canonical hash 固定向量。
- Java agent client：严格 workflow meta、prompt 版本、轮数与调用上限、候选统计、PARTIAL 状态、合法哈希、脱敏审计、attempt 分类、响应大小和严格 UTF-8。
- Java generation service：整批单次 workflow 调用、隐藏输入哈希化、空白保留、L2 硬门禁、no-stdin、问题版本检查、PARTIAL 状态传播。
- 前端：生成 ID 与幂等键恢复、轮询重试、选择与教师审核分离、仅发布 `READY + 已选择 + 已审核` 候选。

## 6. 仍需完成

1. **真实 E2E**：配置 Python API Key，启动 Java、MySQL 和判题沙箱，准备至少一份 active 标程，跑通生成、校验、标程求值、教师审核和 promote。
2. **多标程验收**：分别验证一致、不一致、超时、输出截断和运行失败路径。
3. **取消传播**：Java 任务取消或客户端断开后，Python 尚无显式取消令牌；目前主要依赖 Python 绝对 deadline 与 Java HTTP timeout 收敛。
4. **真实模型质量评估**：按 prompt version 统计有效率、重复率、Repair 触发率、最终 READY 率和 token 成本，再调整 prompt，不直接放宽 Schema 或门禁。
5. **浏览器 E2E**：后端可用后验证刷新恢复、轮询中断、逐条审核、保存草稿和发布交互。

## 7. E2E 验收清单

1. 无 Repair、1 轮 Repair、2 轮 Repair 和部分成功的 meta 均与实际调用一致。
2. 第 2 轮后仍有缺口时立即结束，不出现第 3 轮，模型调用不超过 7。
3. 已知历史输入哈希只命中本地去重，任何角色 prompt、meta 和审计中均找不到该哈希。
4. Reviewer 缺失、重复或越界 index 时整批 fail closed。
5. Generator 返回 `expectedOutput` 或未知字段时整批失败。
6. Java L2 拒绝越界输入且不执行标程。
7. 多份 active 标程不一致时不产生可发布 expected output。
8. Python 120 秒 deadline 与 Java 135 秒 timeout 在慢模型和重试路径下不被重置。
9. 教师未逐条确认的候选不能 promote；题目版本漂移后旧候选不能发布。
