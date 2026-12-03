# 持久提交受理与 RabbitMQ 派发（Ticket 09）

提交接口仍为网关后的 `POST /api/submissions`，成功返回 HTTP 202 和原有 `Result`。新增 `WAITING_DISPATCH` 状态：提交和评测依据已保存，尚未完成消息交接。RabbitMQ 停机时，身份、题目、竞赛校验和数据库正常且容量允许，仍可受理。

```mermaid
flowchart LR
    A[网关提交] --> B[身份、题目及竞赛校验]
    B --> C[本地事务：容量锁、提交与固定依据、待派发任务]
    C --> D[202 等待派发]
    C --> E[持久消息、发布确认及路由检查]
    E --> F[RabbitMQ]
    F --> G[事务提交 READY 和 QUEUED 后 ACK]
    G --> H[有界工作者原子领取]
    H --> I[既有固定版本判题与结果查询]
```

## 受理与幂等

`idempotencyKey` 是可选的 1–128 位 ASCII 字母、数字或 `._:-`。前端每个编辑器为一次提交意图生成 UUID；响应丢失后，用户主动重试相同内容时复用该键。更改题目、语言、代码或竞赛，以及成功受理后再次提交，会生成新键。客户端不自动重发写请求。

同一用户、同一键、相同内容返回已有提交的当前状态，不重新选择评测版本，也不因竞赛随后结束或容量已满而复制提交。同键不同内容返回 `409 / IDEMPOTENCY_KEY_CONFLICT`。键按大小写区分；未提供键的旧客户端仍能提交，每次按新请求受理。

身份及领域事实查询在受理事务外完成。提交服务在短事务内锁定所属表 `oj_submission_admission` 的单例行，重新检查幂等和全局/用户容量，再同时保存 `oj_submission` 的固定版本与计分上下文，以及 `oj_judge_task` 的待派发记录。仅在提交成功后返回 202；任一写入失败时全部回滚。数据库唯一索引提供最终幂等约束。

全局待判上限默认 1000，包含等待派发、排队、编译、运行和等待重试；用户待判上限沿用默认 3。容量锁在多个应用实例间生效，不访问用户表。核算使用带数量上限的锁定当前读，即使加入已有 REPEATABLE_READ 重测事务，也不会漏算锁前刚受理的提交。全局满返回 `503 / SUBMISSION_CAPACITY_EXCEEDED`，个人满返回 429，均明确本次未受理。已有待办不会因降低容量而被删除。

## 消息交接与执行

提交服务拥有两个新增表。`oj_submission_admission` 只用于受理串行化；`oj_judge_task` 每个 `(submission_id, evaluation_round)` 唯一，同时承担 Outbox、消费者收件状态和待执行任务，不再维护第二份内存队列作为事实来源。

| 任务状态 | 含义 | 对外状态 |
| --- | --- | --- |
| `WAITING_DISPATCH` | 等待发布，或已获发布确认、等待消费者持久接收 | `WAITING_DISPATCH` |
| `READY` | 消费者事务已提交，可由任意工作者领取 | `QUEUED` |
| `RUNNING` | 工作者已原子领取，使用既有并发沙箱执行 | `QUEUED`、`COMPILING`、`RUNNING` |
| `RETRY_WAIT` | 基础设施故障，等待本轮下次尝试 | `RETRY_PENDING` |
| `EXHAUSTED` | 本恢复周期已耗尽，允许受控教师重试 | `FAILED / SYSTEM_ERROR` |
| `DONE` | 本轮完成或已被新轮次取代 | 当前有效轮次的结果 |

AMQP JSON v1 仅含 `schemaVersion`、`taskId`、`submissionId`、`evaluationRound`。消息为 persistent，交换机和队列为 durable；开启 correlated publisher confirms、publisher returns、mandatory routing。确认超时、连接故障、NACK 或无法路由均保留待派发状态，使用相同任务标识退避重投。失败分别记录在 `dispatch_attempts` 和固定错误码中，不增加 `execution_attempts`。

发布器每批最多扫描 20 条，按到期时间排序，使用数据库时间和原子带期限领取；网络请求不持有数据库行锁。进程退出后，未确认记录在领取期限过后重新可派发。发布确认丢失可能产生重复消息，系统以持久任务的唯一身份及状态转移吸收重复。

消费者使用 Spring `RabbitTemplate.execute` 做短轮询，每次以手动 ACK 获取一条消息，每批最多 20 条。先在数据库事务中校验任务身份与轮次，保存 `READY` 并更新公开进度，再确认消息。数据库失败时 NACK/requeue，并对后续轮询退避；ACK 丢失后的重投不会重置已经领取或完成的任务。协议非法消息直接拒绝，不记录原始消息体。

工作者按配置并发数预留本机槽位，在短事务内原子领取 `READY` 或到期 `RETRY_WAIT`；线程池拒绝时恢复 `READY`，不消耗执行重试预算。正常 CE、RE、TLE、WA 仍产生既有最终结果。原有终态竞赛重测也在重置事务内建立新轮次待派发记录，取消事务提交后的内存投递窗口。榜单将等待派发及等待重试视为待判，继续排除教师试做。

Ticket 10 补齐了 `RUNNING` 任务的实例 owner、独立续租、过期恢复、基础设施有限重试和结果隔离，详见[判题恢复说明](judge-recovery.md)。新实例启动不会把其他实例的活动任务直接判为系统错误。

## 部署与配置

先只读检查虚拟机内存、磁盘和现有容器占用。`infra/rabbitmq/compose.yml` 固定 RabbitMQ `4.3.7-management`，使用独立持久卷和稳定 hostname；容器限制为 512 MiB、1 CPU、256 进程，内部内存水位 384 MiB、磁盘空闲下限 1 GB。单节点持久化不提供主机故障高可用。

```bash
cd infra/rabbitmq
cp .env.example .env
# 在虚拟机本地填写私网接口和随机管理密码；该文件禁止提交。
docker compose --env-file .env up -d
```

通过私网管理界面 `http://<VM-private-IP>:15672` 登录，创建无管理标签的 `codingstar_app` 用户。在 `codingstar` vhost 给该用户的 configure/write/read 均配置为 `^codingstar[.]judge[.]v1$`。管理账号只用于运维，应用只持有该受限账号；如果自定义队列或交换机名，需要同步修改权限正则。仅在受控私网开放 5672 和管理端口。

健康检查的 CLI Erlang 进程单独限制 scheduler、异步及 dirty scheduler 线程数；只设置服务端 Erlang 参数不能限制该进程。容器设置 `ulimits.core=0` 和 `ERL_CRASH_DUMP_BYTES=0`，避免诊断进程失败时持续产生大体积转储、耗尽共享磁盘。保留轮转日志用于排查。参数说明见 [RabbitMQ 配置](https://www.rabbitmq.com/docs/configure)和[运行时设置](https://www.rabbitmq.com/docs/runtime)；更新已运行容器时应保持原 hostname 与命名持久卷，通过 Compose 重建容器以应用限制。

应用私有 `.env` 填写 `RABBITMQ_HOST/PORT/VHOST/USERNAME/PASSWORD`，再用现有 `scripts/run-service.ps1 server` 启动。无需向 Nacos 注册 RabbitMQ。

| 环境变量 | 默认值 | 用途 |
| --- | --- | --- |
| `JUDGE_DISPATCH_MAX_PENDING` | 1000 | 全局持久待判上限 |
| `JUDGE_MAX_PENDING_PER_USER` | 3 | 用户待判上限 |
| `JUDGE_DISPATCH_POLL_MS` | 1000 | 发布、接收、领取各自的轮询周期 |
| `JUDGE_DISPATCH_BATCH_SIZE` | 20 | 每批扫描/接收上限 |
| `JUDGE_DISPATCH_CONFIRM_TIMEOUT_MS` | 3000 | 发布确认等待期限 |
| `JUDGE_DISPATCH_PUBLISH_LEASE_MS` | 30000 | 发布器领取期限 |
| `JUDGE_DISPATCH_RETRY_INITIAL_MS` / `RETRY_MAX_MS` | 10000 / 60000 | 派发重试退避范围 |
| `JUDGE_MAX_CONCURRENT_JOBS` | 2 | 本机工作者并发 |
| `JUDGE_DISPATCH_QUEUE_MAX_LENGTH` | 10000 | RabbitMQ 就绪消息数量上限 |

队列同时限制消息体总量为 16 MiB，溢出使用 `reject-publish`，避免默认丢弃旧消息。修改持久队列参数需要停发并安排迁移，不能直接以不同参数重新声明同名队列。连接和 channel RPC 各限定 3 秒，框架透明发布重试关闭；恢复由数据库待派发记录负责。发布、接收、工作者各有独立开关 `JUDGE_DISPATCH_{PUBLISHER,CONSUMER,WORKER}_ENABLED`，默认均为 true，可用于受控演示故障。

## 迁移与核查

停止旧应用并等待在途执行结束，备份原库后执行现有 `scripts/user_service_database.py migrate/grant/verify`。迁移新增表、可空幂等键及索引，保留历史 ID、代码、版本和完成结果；对已有固定版本 `QUEUED` 记录幂等建立待派发任务并改为等待派发。不使用当前题目数据伪造历史版本；未绑定版本的待判历史记录需先按[固定版本迁移说明](fixed-evaluation.md) 处理。迁移需停写，不能与旧内存派发器并行运行。

运行账号仍只持有所属表 DML 权限。两个新增表暂归 `oj-core` 中的提交领域，后续拆出提交服务时一起迁移账号归属；用户服务不能访问它们。schema 不由应用启动执行。

可通过管理连接查询 `oj_judge_task` 的状态数量、`dispatch_attempts`、`execution_attempts`、`last_dispatch_error`、`published_at` 和 `received_at` 排查交接，避免导出源码、隐藏测试数据及凭据。回退前须恢复派发、完成所有待办并停止当前消费者和工作者；存在等待/运行任务时不可直接切回不能识别新状态的旧核心。回退继续使用最新数据库，不用旧备份覆盖新增提交。

自动回归覆盖公共提交接口的事务回滚、应用重建、幂等冲突、并发受理、容量及消息接收回滚，并验证 AMQP 协议非法输入和前端主动重试标识。`MySqlDispatchCapacityLiveTests` 另外验证真实 MySQL 旧 RR 快照与新提交的容量竞争；仅在显式提供 `codingstar_t09capacity_<12位十六进制>` 隔离库和测试连接后启用，默认跳过。真实故障验收需使用隔离数据库/vhost，经网关验证：队列停机仍受理、应用重启后补发、丢失发布确认后重投、持久消息跨 broker 重启、数据库接收失败不 ACK，以及普通/竞赛判题与榜单。单元测试不替代这些环境验收。

发布确认和消费者确认是两个独立环节，相关语义见 [RabbitMQ confirms](https://www.rabbitmq.com/docs/confirms)；队列限额与拒绝发布见 [RabbitMQ queue length](https://www.rabbitmq.com/docs/maxlength)，客户端使用 [Spring AMQP](https://docs.spring.io/spring-amqp/reference/amqp/template.html) 提供的 API。
