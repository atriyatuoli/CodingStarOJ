# AI 测试用例生成接口文档

**文档版本**：Workflow v1  
**更新时间**：2026-08-14  
**适用范围**：普通非交互题的 AI 候选输入生成、审核、标程求值与教师发布

## 1. 目标与不可变约束

前端为已有题目创建测试输入生成任务。Java 后端从数据库读取可信题目数据、组织任务并调用 `agent/` 下的 Python 服务；Python agent 在单次生成请求内部执行多角色闭环工作流；Java 最终执行权威校验、标程多解对拍、持久化和 promote。

以下约束在所有实现中必须成立：

1. LLM 只负责规划、提出、审核和修复**输入数据**，永远不得生成、补全、猜测或审核 `expectedOutput`。
2. `expectedOutput` 只能由教师维护的 active 标程在受限沙箱中运行得到。
3. 已有隐藏测试用例的原文不得离开 Java 进程。Java 可以把计数、分类统计和输入哈希发送给 Python 服务，但 `inputHashes` 进入 Python 后只能由 deterministic dedupe 使用，绝不能进入任何 LLM prompt。Planner 最多接收 `existingCount` 和 `categoryCounts`。
4. Python 的 deterministic validation/dedupe 是生成工作流的前置过滤，不替代 Java 的权威 L1/L2。
5. Reviewer 是 `generate` 工作流内部的独立 LLM 调用，不存在对外的 `/v1/test-cases/validate` HTTP 端点。
6. 初始 Planner/Generator/Reviewer 完成后，最多再执行 `maxRepairRounds=2` 轮定向 Repair。每轮 Repair 都必须重新经过 deterministic validation/dedupe 和独立 Reviewer；不得执行第 3 轮 Repair。
7. 任一候选只有经过 deterministic validation/dedupe、独立 Reviewer 接受、Java L1/L2 通过且标程执行成功后，才能成为 `READY`。
8. Schema、预算、Reviewer 映射或安全校验出现不确定结果时必须 fail closed，不得把未验证候选降级为可发布候选。

当前范围支持输入格式明确的普通非交互题。Special Judge、多解题、交互题和输出型题目暂不在本契约范围内。

## 2. 角色边界与完整链路

### 2.1 组件职责

| 组件 | 职责 | 不得承担的职责 |
| --- | --- | --- |
| 前端 | 提交生成策略、展示候选、教师审核与 promote | 提交题面、模型配置、隐藏用例或确认 LLM 输出正确 |
| Java 后端 | 读取可信题目、构造已有用例摘要、任务状态机、权威 L1/L2、标程对拍、审计与持久化 | 将隐藏用例原文发送给 Python/LLM；让 LLM 产生 expected output |
| Python workflow | Milvus 知识检索、Planner、Generator、本地确定性预检/去重、独立 Reviewer、受限 Repair | 访问业务数据库、标程、隐藏用例、判题机或正式用例写入接口 |
| Planner | 根据题目、InputSpec、目标分类以及最多包含 `existingCount`/`categoryCounts` 的计数摘要制定覆盖计划 | 接收 `inputHashes`、直接产出 expected output 或绕过后续审核 |
| Generator | 按结构化计划生成候选输入 | 接收任何已有输入哈希、判断候选最终合法、生成 expected output |
| deterministic validation/dedupe | 独占保存和使用 `inputHashes`，执行 Python 侧字节/Schema/格式预检、本批及已有输入去重 | 把哈希写入共享角色状态、LLM prompt、响应 meta 或审计日志；取代 Java 权威 L1/L2 |
| Reviewer | 使用独立上下文审核候选语义、类别与覆盖价值 | 接收任何输入哈希、查看 Generator 的思维过程、默认相信 Generator、产生 expected output |
| Repair | 根据题面、InputSpec、类别/数量缺口、机器拒绝码和有限修复指令补充候选 | 接收 `existingSummary`、任何输入哈希、已接受候选原文、角色消息历史或 Reviewer 长解释；重写已接受候选、无限迭代、放宽约束 |
| 标程沙箱 | 运行所有 active 标程并生成、核对 expected output | 使用 LLM 输出作为答案 oracle |

### 2.2 端到端流程

```text
前端创建任务
  -> Java 读取题目、InputSpec 和已有用例摘要
  -> POST /v1/test-cases/generate
       -> 可选 Milvus 知识检索（独立、有限的参考资料）
       -> Initial pass: Planner
                        -> Generator
                        -> deterministic validation/dedupe
                        -> independent Reviewer
       -> Repair round 1（按需）: Repair
                                  -> deterministic validation/dedupe
                                  -> independent Reviewer
       -> Repair round 2（按需）: Repair
                                  -> deterministic validation/dedupe
                                  -> independent Reviewer
       -> 返回已审核候选 + _meta.workflow
  -> Java 权威 L1
  -> Java 权威 L2
  -> active 标程沙箱执行与多解对拍
  -> 可选历史 WA 区分度评分
  -> 教师审核
  -> promote
```

Planner 与 Generator 必须执行；Reviewer 只在该批存在通过确定性预检的候选时调用。初始批或第 1 轮 Repair 后仍有数量/类别缺口，并且剩余 deadline 与调用预算足够时，可以继续下一轮 Repair。每轮只处理剩余缺口，已接受候选保持不变并继续参与去重。默认最多执行 2 轮 Repair；第 2 轮 Repair 的审核阶段结束后工作流立即结束。

## 3. Java 对前端任务接口

### 3.1 创建生成任务

`POST /api/problems/{problemId}/test-case-generations`

前端只提交策略，不重复提交题面：

```json
{
  "caseCount": 12,
  "strategy": "BALANCED",
  "categories": ["NORMAL", "BOUNDARY", "MINIMUM", "MAXIMUM", "ADVERSARIAL"],
  "avoidExistingCases": true,
  "seed": 20260814,
  "additionalRequirements": "重点覆盖空集合、重复元素和最大数据范围。"
}
```

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `caseCount` | integer | 是 | 目标数量，范围 `1-20` |
| `strategy` | enum | 是 | `BALANCED`、`BOUNDARY`、`RANDOM`、`CUSTOM` |
| `categories` | string[] | 否 | 允许的目标分类 |
| `avoidExistingCases` | boolean | 否 | 默认 `true` |
| `seed` | long | 否 | 用于审计和尽量复现，不保证不同模型版本间完全一致 |
| `additionalRequirements` | string | 否 | 最多 1000 字，始终按不可信数据处理 |

成功时返回 HTTP `202 Accepted`。可选请求头 `Idempotency-Key` 用于避免重复创建；幂等绑定必须包含操作者、题目版本和规范化请求摘要。

### 3.2 查询任务

`GET /api/test-case-generations/{generationId}`

任务状态可为 `QUEUED`、`GENERATING`、`VALIDATING`、`EXECUTING`、`SUCCEEDED`、`PARTIAL_SUCCESS`、`FAILED`、`CANCELLED`。Java 对外 stage 维持 `SPEC`、`GENERATE`、`VALIDATE`、`EXECUTE`、可选 `SCORE` 和 `COMPLETE`；Python 内部细分阶段通过调用审计及 `_meta.workflow` 记录，不要求前端为每个角色新增任务状态。

候选示例：

```json
{
  "candidateId": "case_01",
  "category": "BOUNDARY",
  "inputData": "-1000000000 1000000000\n",
  "explanation": "覆盖两个相反边界值。",
  "expectedOutput": "0\n",
  "validationStatus": "READY",
  "solutionAgreement": "AGREED",
  "oracleFingerprint": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
  "discriminationScore": 2,
  "validationDetail": "{\"agentWorkflow\":{\"reviewed\":true},\"l1\":{\"passed\":true},\"l2\":{\"passed\":true},\"execute\":{\"passed\":true}}",
  "warnings": []
}
```

`READY` 表示候选已通过 agent 工作流、Java 权威 L1/L2 和标程执行。Reviewer 的接受结论本身不能使候选成为 `READY`。

### 3.3 保存与 promote

- `POST /api/test-case-generations/{generationId}/save-draft`
- `POST /api/test-case-generations/{generationId}/promote`

两者都只能接受属于当前任务、题目版本未漂移且状态为 `READY` 的候选。promote 只执行短事务数据库写入，不在请求中重新调用 LLM 或沙箱。

## 4. Java 到 Python Agent 的 HTTP 契约

Python agent 对 Java 暴露以下端点：

| 端点 | 职责 |
| --- | --- |
| `POST /v1/input-spec/extract` | 在 InputSpec 缓存缺失时，从题面提取结构化输入规格与 assumptions |
| `POST /v1/test-cases/generate` | 在一次 HTTP 请求内部执行完整闭环工作流并返回已审核候选 |

测试用例生成只有一个 HTTP 接口。**没有** `POST /v1/test-cases/validate`；语义 Reviewer 是 `generate` 内部的一次独立模型调用，而不是 Java 再调用的外部端点。

### 4.1 Generate 请求

请求根对象只包含 `problem`、`generation`，并可选包含 `existingSummary`。`inputSpec` 位于 `generation.inputSpec`，不是根字段。所有对象严格拒绝未知字段。

当前 Java 始终写入 `generation.inputSpec`：已有规格时发送结构化对象，没有规格时发送 `null`。

```json
{
  "problem": {
    "problemKey": "a-plus-b",
    "title": "A + B",
    "description": "给定两个整数，求它们的和。",
    "inputDescription": "一行两个整数 a 和 b。",
    "outputDescription": "输出 a+b。",
    "constraintsText": "-1000000000 <= a,b <= 1000000000",
    "sampleInput": "1 2\n",
    "sampleOutput": "3\n"
  },
  "generation": {
    "caseCount": 6,
    "strategy": "BALANCED",
    "categories": ["NORMAL", "BOUNDARY", "ADVERSARIAL"],
    "seed": 20260814,
    "additionalRequirements": "覆盖符号不同的输入。",
    "inputSpec": {
      "lines": [
        {
          "repeat": "1",
          "tokens": [
            {"type": "INT", "min": -1000000000, "max": 1000000000},
            {"type": "INT", "min": -1000000000, "max": 1000000000}
          ]
        }
      ],
      "maxTotalTokens": 2,
      "maxBytes": 64,
      "semanticRules": []
    }
  },
  "existingSummary": {
    "existingCount": 128,
    "inputHashes": [
      "8f434346648f6b96df89dda901c5176b10a6d83961dd3c1ac88b59b2dc327aa4"
    ],
    "categoryCounts": {
      "NORMAL": 54,
      "BOUNDARY": 31,
      "ADVERSARIAL": 43
    }
  }
}
```

`existingSummary` 的契约固定为：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `existingCount` | non-negative integer | 当前 Java 摘要中的 canonical input 数量：始终包含非空公开 sample，并在 `avoidExistingCases=true` 时包含已有正式用例 |
| `inputHashes` | string[] | Java 使用当前 canonicalization 版本计算的输入 SHA-256；每项严格为无 `sha256:` 前缀的 64 位 lowercase hex，不得混入输入原文、前缀或可逆编码 |
| `categoryCounts` | object<string, non-negative integer> | 已知分类的数量摘要；未知分类不得由模型自行扩展为请求枚举 |

协议层允许省略 `existingSummary`，Python 在省略时按空摘要处理；**当前 Java 实现始终发送该对象**。没有可摘要输入时发送 `{"existingCount":0,"inputHashes":[],"categoryCounts":{}}`，有输入时发送非空值。当前 Java 会始终纳入非空公开 sample 的哈希，并仅在 `avoidExistingCases=true` 时再纳入已有正式用例；`categoryCounts` 当前发送空对象。不得用空字符串、截断原文、样例外的隐藏输入片段代替哈希。公开 sample 可以作为题面的一部分发送，但隐藏用例原文不得离开 Java。

Python 解析请求后必须立即拆分安全摘要与私有去重状态：`existingCount`/`categoryCounts` 可以形成 Planner 的计数摘要，`inputHashes` 只能进入 deterministic dedupe 的私有集合。哈希不得复制到 workflow 共享角色状态，不得进入 Planner、Generator、Reviewer、Repair 的消息，不得出现在 `_meta.workflow` 或调用审计中。

### 4.2 Generate 响应

响应根对象严格只允许 `testCases` 与 `_meta`。接入 Milvus 后，`_meta` 新增可选 `retrieval` 字段，包含检索状态、耗时、正文字符数与有限的来源列表；Java 校验后将其写入现有调用审计，并在任务查询中返回 `knowledgeRetrieval`。详细格式及维护命令见 [Milvus 知识库接入](AI测试用例Milvus知识库接入.md)。未命中或检索不可用时继续原有流程，权威校验要求保持一致。

```json
{
  "testCases": [
    {
      "category": "BOUNDARY",
      "inputData": "-1000000000 1000000000\n",
      "explanation": "覆盖相反符号的极值。",
      "coveredRisks": ["signed-boundary", "overflow-prone-solution"]
    }
  ],
  "_meta": {
    "prompt": "workflow-v1: planner/generator/local-validator/reviewer/repair",
    "promptTokens": 1240,
    "completionTokens": 380,
    "durationMs": 18340,
    "workflow": {
      "version": "multi-role-v1",
      "status": "COMPLETED",
      "maxRepairRounds": 2,
      "repairRounds": 1,
      "maxStageCalls": 7,
      "stageCalls": 5,
      "maxModelCalls": 7,
      "modelCalls": 5,
      "stageCallCounts": {
        "planner": 1,
        "generator": 1,
        "reviewer": 2,
        "repair": 1
      },
      "promptVersions": {
        "planner": "planner-v1",
        "generator": "generator-v1",
        "reviewer": "reviewer-v2",
        "repair": "repair-v2"
      },
      "generatedCount": 2,
      "localAcceptedCount": 2,
      "reviewedCount": 2,
      "approvedCount": 1,
      "rejectedCount": 1,
      "rejectionReasons": {
        "SEMANTIC_RULE": 1
      },
      "truncated": false,
      "deadlineReached": false,
      "callLimitReached": false,
      "workflowFailure": null
    }
  }
}
```

候选对象只能包含 `category`、`inputData`、`explanation` 和 `coveredRisks`。出现 `expectedOutput`、模型配置、Reviewer 私有意见或其他未知字段时，整个响应视为 Schema 失败。

`_meta` 和 `_meta.workflow` 均按白名单严格解析，未知字段、缺失字段和统计矛盾都会使 Java 拒绝整个响应。`approvedCount` 必须等于 `testCases` 数量；阶段计数之和必须等于 `stageCalls`；Repair 不得超过 2 轮；默认调用上限不得超过 7。元数据只记录聚合统计，不返回 chain-of-thought、完整 prompt、隐藏数据、API Key 或 Authorization。`status` 可为：

- `COMPLETED`：工作流正常结束，已完成初始 pass，并可能执行 0、1 或 2 轮 Repair；
- `PARTIAL`：预算耗尽或可恢复阶段失败，但仍存在经过 Reviewer 接受的候选；
- `FAILED`：没有任何可安全返回的已审核候选，此时应以错误响应返回而不是伪造空成功。

每个最终返回候选必须能映射到最近一次成功 Reviewer 结论。Reviewer 结果缺项、重复索引、未知索引或结果数量不一致时 fail closed。

## 5. Python 内部闭环工作流

### 5.1 Planner

Planner 接收不可信的题面数据、InputSpec、生成目标和经过白名单投影的已有数据计数摘要。该摘要最多包含 `existingCount` 与 `categoryCounts`，不得把整个 `existingSummary` 传给 Planner，尤其不得包含 `inputHashes`。Planner 输出严格结构化覆盖计划，至少描述目标分类配额、边界/风险维度和应避免的重复模式。Planner 不输出候选输入，也不接触 expected output。

### 5.2 Generator

Generator 只接收题目数据、InputSpec、生成策略和 Planner 的结构化计划，按计划生成不超过请求数量的候选。Generator 不接收 `existingSummary` 或任何输入哈希；重复规避由计划中的非敏感覆盖指导和后续 deterministic dedupe 完成。生成结果严格禁止 `expectedOutput`。`seed` 和服务端固定采样参数应传给模型 API；模型、temperature、system prompt 和预算不能由 Java 或前端覆盖。

### 5.3 Deterministic validation/dedupe

Python 在每次 Generator 或 Repair 后执行确定性处理：

- 严格 JSON Schema 与未知字段拒绝；
- UTF-8、单候选字节数、候选数量和允许 category 检查；
- 可确定执行的 InputSpec 预检；
- 本批次精确去重；
- 与 `existingSummary.inputHashes` 去重；
- 稳定生成内部 candidate index，供 Reviewer 映射。

`inputHashes` 及运行中派生的候选哈希只能保存在 deterministic dedupe 的私有状态中。该组件只向 orchestrator 输出“通过的候选”和机器可读拒绝码，不输出或回传具体哈希。

Python 预检通过不代表 Java L1/L2 通过。Python 不得为了去重而修改内部空白或输入语义；canonicalization 版本必须与 Java 明确约定，最终仍以 Java 结果为准。

### 5.4 Independent Reviewer

Reviewer 必须是独立 LLM 调用和独立上下文，只接收：

- 题目与 InputSpec；
- 白名单质量要求：`strategy`、允许的 `categories` 和最多 1000 字的 `additionalRequirements`；
- Planner 的结构化 `focus`、`coveredRisks` 与 `globalGuidance`，不包含容易误导增量审核的总数量配额；
- candidate index、category 与 `inputData`。

Reviewer 不接收 Planner/Generator 的对话、思维过程、原始 response、Generator explanation、`existingSummary` 或任何输入哈希，也不得被告知“这是你生成的输入”。Reviewer 对每个 index 只返回 `valid`、机器可读 `violations` 和简短 `reason`。`violations` 最多 10 项、不得重复，并且只能取 `STRUCTURE_INVALID`、`SEMANTIC_RULE`、`CATEGORY_MISMATCH`、`ADDITIONAL_REQUIREMENT`、`COVERAGE_MISMATCH`、`REDUNDANT_COVERAGE`。Reviewer 的自然语言理由不会进入下一角色；编排器只根据原因码映射出固定、有限的 Repair 纠正要求。Reviewer 不生成修复建议、替代输入或 expected output。

### 5.5 Bounded Repair

初始 Reviewer 或第 1 轮 Repair 的 Reviewer 完成后，如仍存在明确缺口且预算允许，可以调用下一轮 Repair。Repair 的输入白名单包含题面、InputSpec、白名单质量要求、保留 `focus/coveredRisks/globalGuidance` 的类别/数量缺口、机器拒绝码和由编排器合成的固定修复指令；失败摘要只保留当前缺口分类，拒绝码集合会排序去重，并优先为每个目标分类保留最近的代表性失败。不接收 `existingSummary`、已有输入哈希、已接受输入哈希、已接受候选原文、角色消息历史或 Reviewer 理由。Repair 只补充缺失候选，不修改已经接受的候选。

每轮 Repair 输出必须再次经过 deterministic validation/dedupe 和独立 Reviewer。默认 `maxRepairRounds=2`；第 1 轮后仍有缺口可以进入第 2 轮，第 2 轮 Reviewer 完成后无论数量是否达到目标都终止工作流，不得继续第 3 轮 Repair。数量不足但存在安全候选时返回 `PARTIAL`，没有安全候选时失败。

## 6. Deadline、调用预算与重试

预算由服务端配置固定，前端和 Java 业务请求不得覆盖。至少配置：

- 单次 generate 工作流绝对 deadline，Python 默认 `120s`；
- 最大 Repair 轮数，默认 `maxRepairRounds=2`；
- 最大 LLM logical calls；
- 最大 provider attempts，包含网络重试和 structured-output fallback；
- 最大输入/输出字节、completion tokens 和候选数。

工作流为最坏路径预留的 LLM logical-call 上限为 `3 + 2 * maxRepairRounds`：Planner、Generator、初始 Reviewer 最多 3 次，每轮 Repair 再最多消耗 Repair 与 Reviewer 各 1 次。某批没有预检通过候选时会跳过该批 Reviewer，因此实际调用数可以低于预算。默认 `maxRepairRounds=2`，上限为 7 次。Deterministic validation/dedupe 不调用 LLM。若未来某阶段拆分并行调用，也必须共享同一个调用预算，不能按 category 重置预算。

所有阶段共享 Python 的 `120s` 绝对 deadline，不允许每个阶段重新获得完整超时。发起调用前必须检查剩余时间，并把 transport timeout 限制在剩余时间内。Java agent HTTP timeout 默认 `135s`，为 Python 工作流预留 15 秒传输和收尾余量；Java 请求取消或 deadline 到期后，Python 应停止继续调用模型。单次 provider transport timeout 仍可配置为更小的值，但不能突破剩余 workflow deadline。

仅网络错误、`429` 和明确可恢复的部分 `5xx` 可在剩余预算内指数退避并遵守 `Retry-After`。鉴权失败、Schema 错误、内容违规和普通 `400` 不得盲目重试；只有服务商明确表示不支持 `response_format` 时，才允许 structured-output fallback。每次重试和 fallback 都消耗 provider-attempt 预算。

预算耗尽时：

- 只返回已经通过独立 Reviewer 的候选；
- 未审核、映射不完整或只通过 Generator 的候选全部丢弃；
- 有安全候选则 `_meta.workflow.status=PARTIAL`；
- 无安全候选则返回明确的 `504` 或预算耗尽错误，fail closed。

## 7. Java 权威校验与 expected output

Python 返回后，Java 必须独立执行：

1. **L1**：严格 UTF-8、非空、字节限制、换行规范、本批和已有用例去重。规范化不得折叠内部空白或改变输入语义。
2. **L2**：依据当前题目版本绑定的 InputSpec 检查行数、token 数、类型、范围、总规模和所有可确定规则。L2 violation 是硬门禁，必须标记 `SPEC_VIOLATION`，不能作为 advisory 后继续变为 `READY`。
3. **标程执行**：所有 active 标程在共享 `SandboxSlots` 下编译和运行；输出截断、超时、运行失败或读取失败均不能生成 expected output。
4. **多解对拍**：多份 active 标程输出一致才标记 `AGREED`；不一致标记 `SOLUTION_DISAGREEMENT`。单标程应记录 `SINGLE` 及 oracle fingerprint。
5. **持久化**：只有完整通过上述步骤的候选写入 `expectedOutput` 并标记 `READY`。

LLM 的任何响应中一旦出现 `expectedOutput`，必须按协议违规拒绝，禁止忽略该字段后继续使用候选。

## 8. Fail-closed 与错误语义

以下情况不得返回可发布候选：

- 任一 LLM 响应无法严格解析或包含未知字段；
- Planner/Reviewer index 映射缺失、重复或越界；
- Reviewer 不可用，且候选尚未被成功审核；
- 任一 Repair 轮候选未经 deterministic validation/dedupe 或 Reviewer；
- deadline、调用预算或响应大小已超限；
- Java L1/L2 失败；
- 标程失败、输出过大或多标程不一致；
- 题目版本、InputSpec 版本或 oracle fingerprint 漂移。

建议 HTTP/业务错误映射：

| HTTP/业务码 | 场景 |
| --- | --- |
| `400` | 请求 Schema、数量或枚举非法 |
| `403` | 任务不属于当前操作者 |
| `404` | 题目或任务不存在 |
| `409` | 幂等冲突、状态或题目版本冲突 |
| `422` | 题型不支持，或闭环结束后没有合格候选 |
| `429` | 用户、系统或模型调用配额超限 |
| `502` | 模型响应、Reviewer 映射或工作流协议非法 |
| `504` | 总 deadline 到期且无安全候选 |
| `500` | 内部处理或持久化失败 |

## 9. Prompt 版本与审计

每个角色使用独立、不可由请求覆盖的 system prompt 和 JSON Schema。构建角色 prompt 前必须按该角色契约进行独立的字段白名单投影，禁止直接序列化 request、`existingSummary` 或 workflow state。题面、`additionalRequirements` 和 InputSpec 仅可进入明确允许它们的角色 payload，并按不可信数据编码为 canonical JSON。Reviewer v2 接收去除数量配额的结构化覆盖标准；Repair v2 接收白名单质量要求、保留覆盖意图的剩余目标、机器拒绝码和经过长度限制的有限修复指令。所有角色 prompt 都必须断言不含 `inputHashes` 或其他派生输入哈希，有限修复指令也必须经过字段、长度和内容边界检查，不能夹带候选原文或哈希。

当前 Java 成功调用审计保存固定 stage 标签、经严格验证的 `_meta.workflow` 聚合统计、可选 `_meta.retrieval` 来源摘要、token 与本机实测总耗时；生成响应审计不复制 `testCases`，请求审计不复制 `existingSummary`，也不保存知识正文或检索查询。因此隐藏输入哈希和候选输入不会因为审计表而额外扩散。

逐 logical call/provider attempt 审计仍是后续可观测性增强项，目标至少包含：

- `generationId`、trace/request ID、workflow version；
- stage、round、prompt version、schema version、模型标识；
- attempt、开始/结束时间、耗时、HTTP 状态与 provider request ID；
- 输入/输出字节、token 用量、结果状态、错误类别和 fallback 标记；
- prompt hash、response hash 和脱敏后的阶段统计。

后续实现失败 attempt 审计时，成功、超时、HTTP 错误、Schema 错误、Reviewer 映射失败和预算拒绝都要记录。不得记录 API Key、Authorization、隐藏用例原文、`inputHashes`、派生候选哈希或候选输入原文。完整 prompt/raw response 如确需保留，必须加密、设置访问控制和保留期限；默认审计以版本和脱敏统计为主，内容摘要不得复用测试输入去重哈希集合。

`_meta.workflow.promptVersions` 必须与审计记录一致，以便按 prompt 版本比较通过率、重复率、Repair 触发率和成本。

## 10. 测试矩阵

| 层级 | 场景 | 必须断言 |
| --- | --- | --- |
| Python Schema | 根字段、嵌套 `generation.inputSpec`、有/无 `existingSummary` | 根级 `inputSpec` 拒绝；两种摘要请求均可解析；未知字段拒绝 |
| HTTP 数据边界 | existing summary 构造 | Python HTTP mock 只收到 `existingCount`、`inputHashes`、`categoryCounts`，无隐藏输入原文或片段 |
| 哈希隔离 | 捕获 Planner、Generator、Reviewer、Repair 的实际 messages | 已知 `inputHashes` 和派生候选哈希不出现在任何 LLM prompt、`_meta.workflow` 或审计记录中 |
| Planner | 正常、空计划、非法 category、计数摘要 | 最多接收 `existingCount`/`categoryCounts`；严格映射；非法输出 fail closed |
| Generator | 返回 `expectedOutput`、未知字段、超大输入 | 整体协议失败，不宽松提取 |
| Deterministic validation | 非 UTF-8、超限、批内重复、命中已有哈希 | 正确拒绝并计入阶段统计 |
| Reviewer 独立性 | 捕获 Reviewer 请求 | 只包含白名单质量要求、结构化覆盖标准与候选必要字段；不包含 Planner/Generator 对话、思维过程、数量配额和 explanation |
| Reviewer 映射 | 缺 index、重复 index、越界 index、非法 verdict | 不返回未可靠映射的候选 |
| Repair | 初始审核及第 1 轮 Repair 后有缺口 | prompt 只含题面、InputSpec、白名单质量要求、保留覆盖意图的类别/数量缺口、机器拒绝码和有限修复指令；不含 `existingSummary`、候选原文或哈希；最多两轮且每轮再次预检和审核 |
| 轮数上限 | 第 2 轮 Repair 后仍不足 | 立即结束为 `PARTIAL` 或失败，绝不发起第 3 轮 Repair；logical calls 不超过 7 |
| Deadline | 各阶段慢响应、Java 取消 | Python 共享 120s 绝对 deadline；Java 135s timeout；取消后无后续模型调用 |
| 调用预算 | 重试、fallback、Repair 同时发生 | logical call/provider attempt 均不越界 |
| Fail closed | Reviewer 超时或响应损坏 | 未审核候选不出现在 `testCases` |
| `_meta.workflow` | 无 Repair、一轮 Repair、两轮 Repair、部分成功 | repair rounds、calls、stage counts、rejections、prompt versions 一致 |
| Java L1/L2 | agent 接受但格式/范围非法 | Java 硬拒绝，候选不能成为 `READY` |
| 输入语义 | 内部空格、空行敏感输入 | Java/Python 不因 canonicalization 改写原输入 |
| 标程对拍 | 单标程、双标程一致/不一致、超时、输出截断 | expected output 来源和状态正确；失败候选不可 promote |
| Prompt 注入 | 题面伪造 system/JSON/闭合标签 | 只作为数据处理，不改变角色或输出 Schema |
| 审计 | 成功、429、5xx、超时、Schema 失败 | 每个 attempt 有 stage/round/version/status，且无密钥和隐藏原文 |
| 端到端 | 初始 pass 成功、1/2 轮 Repair、数量不足、全部拒绝 | Java 状态、候选数量、PARTIAL/FAILED 和 promote 门禁一致 |

## 11. 配置原则

模型 API Key、Base URL、模型名、各角色 prompt、采样参数、deadline 和调用预算只存在于 Python agent 的服务端配置中。默认 Python workflow deadline 为 `120s`，默认 `maxRepairRounds=2`，默认单候选预检上限为 `65536` 字节；当前环境示例使用 `LLM_WORKFLOW_TIMEOUT_SECONDS=120`、`LLM_WORKFLOW_MAX_ROUNDS=2` 和 `AGENT_MAX_CANDIDATE_INPUT_BYTES=65536`。Java 只持有 agent 地址、共享鉴权 token、默认 `135s` 的 agent HTTP timeout 和响应大小限制。生产环境配置不得提供真实密钥默认值，示例文件只能使用占位符。

本地启动顺序仍为 Python agent、Java 后端和前端。联调时应先确认 InputSpec 缓存、agent workflow version、active 标程和沙箱限制均已就绪，再创建生成任务。
