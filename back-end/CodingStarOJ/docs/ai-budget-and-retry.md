# AI 总期限、共享配额与人工重试

题库服务拥有业务任务和重试链，Python Agent 执行一次受限工作流。Java 不透明重发生成 POST，也不因切换 Nacos 实例而重放请求。模型超时、断线或 5xx 只能说明本地没有确定结果，不能证明提供方已取消或没有计费。

## 期限与调用边界

受理事务用数据库时间将 `deadline_at` 固定为当前时间加 `AI_TOTAL_BUDGET_MS`，默认 30 分钟。排队、等待 RabbitMQ、领取、模型调用、确定性验证均消耗同一业务预算。恢复或续租不会重置该期限；租约最多续到该期限。已过期的排队任务直接失败，不请求模型。

每次 Java→Python 工作流调用使用 `min(业务剩余时间, AI_AGENT_TIMEOUT_SECONDS)`；定向修复再受 `AI_REPAIR_BUDGET_MS` 约束。Java 限制完整响应体的大小及读取总时间，Python 用单调时钟将所有阶段、并行角色、提供方等待和完整响应体读取限制在剩余预算中。数据库时间差转换为相对剩余时间后才形成 HTTP 截止时间；Java 与 Python 主机仍应同步时钟。

生成与修复 POST 携带并回显以下请求头。Nacos 模式缺少或格式错误时，Python 在执行工作流前拒绝请求；过期请求返回 408。Java 验证有效响应的关联信息，错误关联按不确定结果处理，不能写入候选。

| 请求头 | 含义 |
| --- | --- |
| `X-AI-Protocol` | 当前协议为 `1` |
| `X-AI-Task` | `tcg_...` 或 `apg_...` 业务任务编号 |
| `X-AI-Attempt` | 当前数据库领取尝试序号 |
| `X-AI-Request` | 本次工作流调用的 UUID，每次阶段调用独立生成 |
| `X-AI-Deadline-Ms` | 本次调用的 Unix 毫秒截止时间 |

直连调试模式可省略整套请求头，此时只有 Python 本地工作流预算。生产微服务应启用发现和完整协议，Java/Python 同步升级。

`execution` 提供派发次数、领取次数、提取/生成/修复调用次数与人工重试次数；Python `_meta.workflow.attempts` 仍记录实际模型传输尝试，两者含义不同。界面以数据库计算的 `remainingMs` 显示处理中任务的剩余时间，随任务查询刷新，避免浏览器与数据库时钟偏差导致截止日期误导；`deadlineAt` 保留用于审计。生成默认最多一次，Java 定向修复默认最多一次；Python 原有明确 schema 失败后的有限修复仍受模型次数和时间预算约束。它们均与判题重试配额独立。

## 提供方总并发

Java 的并发限制约束有效业务领取，Agent 本地信号量约束本进程模型连接。使用同一提供方账号的所有 Agent 还必须配置相同的 `LLM_QUOTA_REDIS_URL`、`LLM_QUOTA_SCOPE` 和 `LLM_PROVIDER_MAX_CONCURRENT`，默认提供方上限为 4。Nacos 模式必须配置 Redis 地址。独立账号应使用独立 scope；同账号使用不同 scope 会失去总量约束。平台外发往该账号的调用不在此配额内。

部署前，在私有环境中加载 Agent 配置，并在确认提供方没有在途请求后初始化一次：

```powershell
# 从 agent/ 执行；脚本只加载本机 .env，不把凭据放入命令参数。
.\start-agent.ps1 -Action quota-init -ConfirmProviderIdle
.\start-agent.ps1 -Action quota-list
```

Redis Lua 原子领取许可。完整收到确定结果后释放；本地超时、断线、5xx 或进程崩溃时保留许可，不设置 TTL，不把租约到期当作远端取消。容量已满且尚未调用任何模型时返回 429；工作流已调用过模型则返回不确定失败，禁止从头自动再生成。Redis 不可用、状态丢失或各副本上限不一致时拒绝新模型请求，不自动重建空配额。

运维必须通过提供方记录等方式核对远端确已结束，再定向释放 `list` 中对应的许可：

```powershell
.\start-agent.ps1 -Action quota-release -Permit <许可UUID> -ConfirmProviderFinished
```

费用确认与释放许可是两件事。教师允许重新生成不会自动释放仍可能运行的旧请求。若无法核对提供方结束，保留许可并等待人工处理。Redis 持久化与恢复策略须保留该状态；丢失状态后只有确认提供方空闲才能重新初始化。

业务模型请求仅对明确的提供方 429、明确不支持结构化格式的拒绝进行有限重试/降级；超时、断线、5xx 不自动重放。教师主动发起的最小能力检查沿用独立的有限探测预算；就绪探针不调用模型。

## 教师人工重试

仅任务所属教师可重试 `UNCERTAIN` 任务：

```http
POST /api/test-case-generations/{id}/retry
POST /api/admin/problem-generations/{id}/retry
Idempotency-Key: <一次人工操作的稳定键>
Content-Type: application/json

{"confirmPossibleCharge":true,"reason":"已核对提供方记录，决定重新生成"}
```

接口返回 `202` 与新任务编号。新任务重新准入并获得独立期限，保留 `rootGenerationId`、`parentGenerationId` 与原因；源任务保持不确定，关联 `retryGenerationId`。新任务不复制旧候选，仍需完整验证与教师审核。题目版本已变化时不沿用旧测试点请求；重新从当前题目发起生成。

同一源任务只允许一个子任务；重复提交同一键和原因返回同一个子任务，不同键或不同原因返回冲突。浏览器在网络结果未确认时保留键和请求内容，再次核对同一请求。每条任务链默认最多 3 次人工重试，不能通过重试接口无限分叉。旧任务及其迟到响应不能覆盖新任务，旧的不确定候选不能保存、晋升或发布。

| 配置 | 默认 | 含义 |
| --- | --- | --- |
| `AI_TOTAL_BUDGET_MS` | `1800000` | 从受理开始的完整业务预算 |
| `AI_REPAIR_BUDGET_MS` | `300000` | 单次 Java 定向修复工作流上限 |
| `AI_MAX_REPAIR_CALLS` | `1` | 每轮 Java 定向修复调用上限，0 禁用 |
| `AI_MAX_MANUAL_RETRIES` | `3` | 每条业务任务链的人工重试上限，0 禁用 |

升级沿用[离线备份和迁移流程](durable-ai-tasks.md#配置与部署)，先停止旧 AI worker。迁移为旧记录补齐期限和所属用户，并保留原状态、计数和关联；重复执行不延长期限。接口的幂等只保证平台业务受理，不承诺提供方恰好计费一次或支持远端取消。
