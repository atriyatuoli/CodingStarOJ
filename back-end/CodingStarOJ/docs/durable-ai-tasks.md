# AI 任务持久派发与恢复

题库服务拥有两类 AI 任务、候选与审计，以及新增的 `oj_ai_task`。当前共享数据库共 39 张表：用户 1、题库 16、提交评测 12、竞赛 10；旧核心账号没有业务表权限。Python 只处理一次工作流请求，不读写业务表，也不另存业务任务。

## 受理与消息交接

浏览器入口保持不变，校验权限、参数、幂等键和容量后立即返回 `202` 与任务编号。业务任务和 Outbox 在同一本地事务中写入；同库准入锁同时约束多个实例。受理时不请求模型、不检查模型健康，也不等待消息队列或判题沙箱。教师主动使用的 AI 能力检查仍可能调用模型。

Outbox 发布持久消息到耐久交换机、队列，使用 publisher confirm 和 mandatory return；失败记录保留并退避。消息仅含协议版本、任务编号和类型。消费者将任务可靠交接为数据库中的 `READY` 后才 ACK；丢失确认后的重复消息不会重置已领取或结束的任务。模型和判题调用均不占用未确认的 AMQP 消息。

## 执行与故障含义

两类任务共用有界执行器和原子领取协议：owner、租约、尝试序号与 fencing token。领取发生在执行线程开始工作时；独立调度器续租，不受模型等待或消息发布阻塞。数据库时间决定租约有效性，过期租约不能续活。业务写入在提交时复查领取身份和有效租约；成功结果与任务完成记录原子提交，旧响应不能覆盖新状态。

| 情况 | 查询结果与处理 |
| --- | --- |
| RabbitMQ 不可用 | `QUEUED / WAITING_DISPATCH`，已受理任务继续保存在数据库 |
| 尚未调用模型即退出、领取租约过期 | 有界恢复，沿用任务编号，增加领取尝试与 fencing token |
| 没有健康 Agent，或 Agent 明确返回 429 | `QUEUED / WAITING_RESOURCE`，有限等待；耗尽尝试后 `FAILED / CAPACITY_REJECTED` |
| 先前模型调用已完成，后续调用明确返回 429 | 明确容量拒绝，保留已生成内容，不从头重放已付费阶段 |
| 超时、断线、5xx，可能已执行但没有确定结果 | `UNCERTAIN`，停止自动生成，保留任务供查询 |
| 已调用模型后进程退出或丢失租约 | `UNCERTAIN`，拒绝迟到结果，不自动重放 |
| 确定性协议或候选校验失败 | `FAILED`；不会因此从头自动调用模型 |

`UNCERTAIN` 表示结果待确认，不代表模型一定没有执行或没有计费。浏览器停止轮询并显示说明，不能保存或晋升该任务的候选，也不能发布其整题候选。整题仍须通过可执行 validator、标程与独立程序的权威校验，再由教师确认当前版本后发布。已收到且明确失败的候选允许原有的有限定向修复；它不是重放不确定请求。

## 配置与部署

题库复用后端 `.env` 的 `RABBITMQ_*` 和 `AI_AGENT_*`。默认耐久交换机和队列均为 `codingstar.ai.v1`，路由键为 `ai`；单节点 RabbitMQ 持久化不提供主机级高可用。

升级时同步扩展专用 RabbitMQ 应用账号在既有 vhost 的 configure/write/read 权限，仅加入 AI 资源。默认组合可使用 `^codingstar[.](judge|leaderboard|ai)[.]v1$`；不开放管理员标签或任意资源通配权限。自定义交换机、队列名时须同步调整该白名单。权限变更后重启题库连接以声明耐久交换机、队列与绑定。

`AI_DISPATCH_LEASE_MS=30000`、`AI_DISPATCH_RENEW_MS=5000`，续租间隔必须小于租约的一半；`AI_DISPATCH_MAX_ATTEMPTS=5` 只约束可安全恢复或明确未受理的尝试，绝不授权不确定模型请求重放。`AI_DISPATCH_RETRY_MS=10000` 控制资源等待与初始发布退避。两类任务合计受 `LLM_MAX_CONCURRENT_JOBS`、`LLM_MAX_QUEUED_JOBS` 约束；有效领取数在数据库准入锁下跨 Java 实例约束，Python 提供方并发另由共享 Redis 配额约束。详见[总期限、提供方配额与人工重试](ai-budget-and-retry.md)。

离线升级前停止所有旧 AI 写入进程并保存私有备份。使用当前四服务所有权管理入口：

```powershell
python scripts/contest_service_database.py backup --env-file <私有管理员环境文件> --output <新的私有备份路径>
# 仅在确已停止所有旧 AI worker 后设置；允许将旧崩溃任务迁为结果待确认。
$env:AI_WORKERS_STOPPED = 'true'
python scripts/contest_service_database.py migrate --env-file <私有管理员环境文件>
Remove-Item Env:AI_WORKERS_STOPPED
python scripts/contest_service_database.py grant --env-file <私有管理员环境文件>
python scripts/contest_service_database.py verify --env-file <私有管理员环境文件>
```

迁移显式执行 `ai-task-schema.sql`、`ai-task-backfill.sql` 和 `ai-task-budget-backfill.sql`，为旧表补齐期限、计数与重试关联列。旧 `QUEUED` 任务导入 Outbox；没有可靠调用边界的旧运行中任务保守转为 `UNCERTAIN`；旧的不确定记录补入任务日志以供人工处理。已存在的新领取记录不被覆盖，重复迁移不会重置期限、调用计数或重试链。应用不在启动时扫改全部任务，不自动建表，也不修改其他实例活跃的租约。不要将保留有未确认请求的数据库交回不理解此协议的旧 AI worker。

验证入口为两类任务 HTTP、Java↔Agent 协议与消息故障恢复。使用受控 Agent 记录实际调用次数，验证受理回滚、派发后重启、重复消息、领取中断、429、独立续租、租约过期及迟到响应；完整候选链路仍使用真实判题沙箱，验证不产生付费模型请求。
