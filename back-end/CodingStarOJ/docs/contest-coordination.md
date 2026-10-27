# 竞赛发布与赛题引用协调

创建、修改、发布和取消竞赛先保存操作，再由后台恢复执行。题库或网络暂时不可用时，教师看到“已受理，正在处理”，原有状态与引用保留。发布只有在题库完成就绪检查并建立使用预留后才生效。新请求再次发布已发布竞赛仍返回 `409 CONTEST_NOT_DRAFT`。

题库和竞赛目前仍由 `oj-core` 承载。它们通过独立领域接口及各自所属表协作；HTTP 实现也支持跨进程调用。评测数据变更的协调和全轮次重测见[版本变更与重测协调](versioned-rejudge.md)。

## 操作与恢复

| 操作状态 | 可观察行为 |
| --- | --- |
| `RESOLVING` | 意图已保存，逐项解析草稿赛题；每项完成后保存进度 |
| `PREPARING` | 等待题库检查并持久预留旧、新引用的并集 |
| `APPLYING` | 在竞赛本地事务内核对原版本、时间窗口并更新竞赛和引用 |
| `CONFIRMING` | 竞赛变更已生效，等待题库确认使用事实；重复发送同一提交命令 |
| `APPLIED` | 双方确认完成 |
| `ABORTING` | 生效前检查失败或窗口已过；等待题库确认补偿 |
| `FAILED` | 补偿已确认，变更未生效；原竞赛与引用保留 |

`effective` 表示竞赛本地变更是否已经提交。`CONFIRMING` 不能显示为变更失败，也不能因超时撤销已经生效的发布。依赖故障按 1–60 秒退避重试；进程重启后接管到期租约。操作不会因重试次数而自动丢弃。尚未确认的预留不自动到期释放。

竞赛每次只接受一个未完成操作。工作者用租约所有者与递增 fencing token 校验本地写入；领取事务提交后才调用远程接口。题库在自己的短事务内锁定题目、检查有效标程及测试点并写入预留。各阶段均不持有本地行锁等待远程 HTTP。

发布、取消和结束时间延长在最终本地提交时再次使用共享 `Clock` 校验边界。恢复时已经到达开始时间的发布会补偿失败；已经结束的竞赛不能通过延长窗口重新开放提交。多个竞赛仍可引用同一道题。

## API 与界面

- 创建、更新返回 `202` 表示受理，JSON 包装仍使用项目的 `Result`；必须读取 `data.operation`，不能把受理当作发布完成。
- 发布、取消支持 `Idempotency-Key`，创建、更新支持请求体 `operationId`。使用小写 UUID；相同身份、操作和内容的相同标识返回原操作回执，内容冲突返回 `409 OPERATION_ID_CONFLICT`。
- `GET /api/admin/contests/{id}/operations/{operationId}` 查询持久回执。
- `POST /api/admin/contests/{id}/operations/{operationId}/resume` 可主动唤醒同一操作；后台也会自动恢复。
- 管理详情和列表附带最新操作。管理入口继续要求教师身份，其他调用者返回 `404`；内部协议不经网关向浏览器开放。

管理列表与编辑页轮询操作，分别显示未生效、已生效待确认、完成和补偿失败。处理中禁止重复改动；网络响应丢失时，当前页面保留相同请求标识供重试。题库名称不可用时仍能查询回执，并通过 `problemMetadataAvailable=false` 阻止编辑器用缺失名称覆盖赛题。

## 题库使用事实

内部 `POST /internal/v1/problem-uses/{contestId}/{prepare|commit|abort}` 只允许认证的 `oj-core`、`oj-contest`。命令包含操作标识、递增版本、目标引用与可见性，返回 `PREPARED`、`COMMITTED`、`ABORTED`、`REJECTED` 或 `SUPERSEDED`，不包含源码或隐藏测试数据。

重复命令返回既有结果；相同版本不同内容拒绝。旧版本不能覆盖新版本。先收到补偿时保存取消记录，迟到的预留不能复活；提交完成后迟到的补偿不能删除有效使用事实。

不确定期间，题库使用预留与竞赛操作引用并集都参与隐藏查询。题库元数据修改只查询自己持有的使用事实；持有题目锁后再次检查，避免修改与预留交错。预留期间也禁止修改隐藏测试点、激活标程。使用事实存储故障返回 `503 PROBLEM_USE_UNAVAILABLE`，继续保护数据。

## 部署、数据归属与回退

新增四张表，无需修改原有业务行：

| 所属领域 | 表 |
| --- | --- |
| 竞赛 | `oj_contest_operation`、`oj_contest_operation_problem` |
| 题库 | `oj_problem_contest_operation`、`oj_problem_contest_use` |

它们分别位于 `contest-operation-schema.sql` 和 `problem-use-schema.sql`。服务启动不自动建表。部署前停止业务写入、备份数据库，然后沿用已有私有迁移环境执行：

```powershell
python scripts/submission_service_database.py migrate
python scripts/submission_service_database.py grant
python scripts/submission_service_database.py verify
```

迁移通过管理账号为原有竞赛引用回填题库使用事实；运行时没有跨服务写表。迁移拒绝未完成的协调操作。重复执行会在一个事务内重建有效引用事实，适用于停机回退后重新升级；必须先让待处理操作收敛，再停止新版本并回退应用。回退不删除这四张表；基线写入后重新升级必须重跑迁移，不能直接沿用旧引用事实。

默认使用本地领域接口。验证 HTTP 接线时同时设置：

```dotenv
CORE_PROBLEM_CATALOG_HTTP_ENABLED=true
CORE_PROBLEM_USE_HTTP_ENABLED=true
PROBLEM_SERVICE_BASE_URL=http://127.0.0.1:8082
PROBLEM_SERVICE_TIMEOUT_MS=15000
```

内部令牌和 Nacos 发现配置沿用现有私有环境。HTTP 提供方显式注入本地实现，避免客户端回调自身产生循环。

后台默认每秒扫描，租约 60 秒，可通过 Spring 配置 `contest.operations.poll-ms`、`contest.operations.lease-seconds` 调整；租约必须比题库 HTTP 完整响应期限至少长 5 秒。`contest.operations.relay-enabled=false` 仅用于受控验证。协调与重测使用独立调度线程池。日志只记录操作、竞赛、版本、阶段和错误类别。

针对回执和管理 API 的回归入口为 `ProblemUseHttpTests`、`ContestOperationHttpTests`、`ContestServiceImplTests`、`ContestProblemProtectionHttpTests`、`RemoteProblemUseDirectoryTests`。端到端兼容脚本已等待协调完成后再报名和提交。
