# AI 整题生成的日志与测试实施大纲

状态为待实施。范围从教师提交整题任务到草稿落库、失败恢复和教师查看结果。沿用 [跨服务验收条件](10.md)、[审核协议](sandbox-review.md) 和 [预算与重试规则](../../../back-end/CodingStarOJ/docs/ai-budget-and-retry.md)。第一阶段使用合成数据，离线运行，无需模型密钥。

## 一、日志系统

目标是值班人员拿到一个 apg_ 任务号后，能判断卡在哪一步、最后一次已确认的动作是什么、是否有重复计费风险。业务状态以题库持久化记录为准。没有日志时显示证据缺失。

| 顺序 | 交付物 | 验收 |
|---|---|---|
| L1 | 为 AiTaskStore、AiTaskWorker、Agent Budget 和沙箱调用整理事件字典与样例。保留已有字段，注明来源、类型、可空条件与版本 | 同一份合成事件样本通过 Java 和 Python 校验，旧事件仍可读 |
| L2 | 扩展 generation_trace 的只读查询，先支持多份本地日志，再接集中查询。用网关 requestId 找受理记录，用 task 和 attempt 串起执行，用 aiRequest 关联 Agent，用 modelRequest 区分模型尝试。沙箱记录执行编号与任务的关联 | 能还原一次生成、一次拒审修复和一次结果未知。乱序、重叠文件、残缺行和重启均有测试 |
| L3 | 复用 Micrometer 阶段计时，补齐排队、容量等待、模型传输、沙箱执行和落库耗时。按阶段看 P50/P95、失败率、重试数、复用数与未知结果数 | 指标只用有限枚举作标签。连续注入 5 次同阶段同规则失败只告警一次，恢复后解除 |
| L4 | 配置轮转、容量、保留期、访问权限与降级开关。记录清理和回滚步骤 | 模拟磁盘只读、采集端失联、旧版任务。业务状态仍可查，关闭新增采集不会重发任务 |

### 事件和统计约束

- 通用字段为 schemaVersion、timestamp、service、event、task、attempt。分阶段补充 stage、outcome、durationMs、rule 和关联编号。受理前尚无任务号时只记录入口请求号。人工重试用 rootId 和 parentId 关联，保持各任务独立。
- 记录受理提交、派发、领取、模型发送与返回、校验、审核、修复、复用、恢复及终态提交。事务提交前的日志不得宣称成功。阶段顺序优先取题库 sequence，跨服务时间戳仅辅助排序。
- 分开统计工作流请求、已发送的模型请求和供应商报告的用量。REUSED 和本地检查不增加模型调用数。同一任务、尝试、aiRequest、modelRequest 的重复 timing 只计一次。冲突数据标记异常，缺 ID 的旧记录单列未核实统计。缺失用量保持未知，显示报告覆盖率。
- 日志、指标、告警、教师时间线分别设字段白名单。禁止输出提示词、题面、源码、隐藏输入输出、审核原文、原始回答、断点、凭据和异常正文。原始回答存储独立管理，查询工具不得访问。用唯一哨兵字符串验证所有出口。

## 二、测试系统

每个场景包含合成请求、模拟模型或沙箱返回、故障注入位置、预期阶段序列、最终数据库状态、调用次数及禁止出现的字段。失败报告保留场景编号、随机种子、版本和脱敏事件。每个线上缺陷先转成可重复失败的用例。

| 层级 | 入口 | 核心断言 |
|---|---|---|
| 单元与契约 | agent/tests、problem-service 的 Agent 客户端测试 | 两端共用 InputSpec V1/V2、变长数组、空回答、截断、非法审核和修复缺字段样本。比较接受结果与错误分类 |
| 工作流 | test_sandbox_review.py、AiProblemGenerationServiceImplTests | 先沙箱后审核，拒审不算通过，修复后完整复检，失败不生成可发布题目，成功只产生一份草稿 |
| 持久化与故障 | DurableAiTaskHttpTests、ProblemStagesMySqlTests | 重复投递、进程退出、租约过期、迟到响应、写入回滚。检查最终行数、事件顺序、预算和外部调用次数 |
| 页面与权限 | front-end/tests、ProblemStageStreamTests、浏览器回放 | 教师本人、其他教师、学生、会话撤销。断线续传、缺口回查、切换任务、过期响应、修复计数。刷新只读，禁止重发生成 POST |
| 隔离验收 | 独立 MySQL、队列、Docker 执行节点 | 固定种子重放生成器，主解与独立解差分，模拟超时与资源不足。记录数据库隔离级别及实际执行环境 |
| 模型质量 | 单独手动启动的固定题型集 | 记录模型和提示模板版本、首次通过率、修复后通过率、人工抽检结果、耗时及单题费用。限制总调用数和费用，超限停止 |

## 三、首批执行清单

| 顺序 | 先写的测试 | 通过条件 |
|---|---|---|
| T01 | 在 test_generation_trace.py 放入两份相同 timing，再增加一次真实重试 | 重复行只计一次，不同 modelRequest 分别计数，脱敏哨兵不可见 |
| T02 | 在页面回放中打开任务后撤销会话，再切换教师 | 清空旧内容、停止订阅和列表请求，重新认证后只显示当前教师数据 |
| T03 | SSE 保持连接，从排队推进到审核和修复 | 请求次数与题库一致，剩余时间不会冻结，阶段变化不重复发起生成 |
| T04 | 模型发送后断线，随后注入重复消息和迟到响应 | 未知结果不自动重发，旧执行者不能覆盖终态，人工确认后才创建子任务 |
| T05 | 合成一次拒审、定向修复、复检和通过 | 跨服务查询和数据库记录一致，失效断点不复用，最终只有一份草稿 |

### 执行与发布

1. 首批先做 T01–T03 和 L1，再做 L2、T04–T05。每次变更运行下列离线测试。另设浏览器回放作业，明确检查它实际执行过。
2. 每晚在专用环境运行数据库并发、队列恢复、沙箱与日志故障演练。发布前验收 L3、L4。真实模型评估单独授权并设置预算。
3. 报告分别列出通过、失败、错误和跳过数。必跑场景跳过或测试类未匹配时该层不能判通过。新旧日志并读，回滚时停用新读取器和告警，保留原任务与事件。

在各模块目录运行以下基线命令。

```powershell
# agent
.\.venv\Scripts\python.exe -m unittest discover -v -s tests
# back-end/CodingStarOJ
mvn -pl problem-service -am "-Dtest=AiProblemGeneration*Tests,DurableAiTaskHttpTests,ProblemStageStreamTests,ProblemGeneratorCollisionTests" "-Dsurefire.failIfNoSpecifiedTests=false" test
# front-end
npm.cmd test
```

### 2026-12-16 工作区基线

| 范围 | 通过 | 失败或错误 | 跳过 | 未覆盖项 |
|---|---:|---:|---:|---|
| Agent 全量 unittest | 176 | 0 | 5 | 共享 Redis 协调与配额 |
| Java 定向测试，Maven 离线模式 | 77 | 0 | 2 | CODINGSTAR_REPLAY_VALID_PORT、CODINGSTAR_REPLAY_DUPLICATE_PORT 未配置 |
| 前端 npm test | 52 | 0 | 0 | 独立浏览器回放未执行 |

上述数字按测试框架汇总。尚未运行独立 MySQL、真实沙箱和真实模型验收。

首批问题的证据如下。

- T01 已在 generation_trace.usage_summary 复现。把同一 modelRequest 的 100 个提示 Token、费用 0.01 的记录传入两次，汇总得到 2 次、200 个 Token 和 0.02。影响日志汇总，未发现由此触发实际扣费的证据。
- T02 静态检查发现 AiProblemGenerationPage.vue 的 revokeAccess 更新列表 key 并关闭抽屉，GenerationTaskList 随之重新挂载并解除暂停。需回放验证撤销后的网络请求与残留表单。
- T03 静态检查发现 AiProblemGenerationPage.vue 的 state 处理只更新 status 和 stage，AiTaskRetry.vue 展示的 execution 来自旧详情。需回放验证长连接期间计数和截止时间。
