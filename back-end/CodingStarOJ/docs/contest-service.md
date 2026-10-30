# 独立竞赛服务

`contest-service` 将竞赛、赛题引用、报名、发布与修改协调、重测交接和榜单投影注册为 Nacos 服务 `oj-contest`，默认监听 `127.0.0.1:8082`。旧 `server` 应用已从 Maven reactor 与正常启动列表移除。四个业务应用分别是 `oj-user`、`oj-problem`、`oj-submission`、`oj-contest`，另有网关、判题执行与 Python Agent；单机演示部署不构成高可用集群。

## 请求与数据边界

网关显式转发 `/api/contests/**`、`/api/admin/contests/**`、既有 `/api/health` 和接口文档到竞赛服务。用户、题库、提交路径继续转发各自所有者。不存在的 API 返回统一包装的 404；缺少竞赛实例返回 503，绝不自动转给旧核心。浏览器仍使用相对 `/api` 地址、Redis 共享 Cookie 会话与 CSRF，不需要修改前端请求路径。

竞赛只使用 `CONTEST_DB_*` 账号访问以下 10 张表：

| 表 | 用途 |
| --- | --- |
| `oj_contest`、`oj_contest_problem`、`oj_contest_registration` | 竞赛、赛题引用、报名 |
| `oj_contest_operation`、`oj_contest_operation_problem` | 持久发布及修改操作 |
| `oj_contest_rejudge_outbox` | 重测交接 |
| `oj_leaderboard_checkpoint`、`oj_leaderboard_rebuild`、`oj_leaderboard_inbox`、`oj_leaderboard_projection` | 同步游标、幂等重建回执、消费去重与计分事实 |

共用数据库现为 39 张表，用户 1、题库 16、提交评测 12、竞赛 10，题库包含持久 AI 任务表。正常部署中旧核心账号仅有 `USAGE`，不能读写任何业务表。它保留为离线回退对象，不能作为正常运行账号。共享 Java 库只提供 DTO、契约、工具和无 SQL 的客户端；其他所有者代码仅以测试依赖参与跨领域回归，不打入竞赛 JAR。

竞赛以调用方 `oj-contest` 和 `INTERNAL_CONTEST_TOKEN` 访问用户资料、题目目录/就绪状态/使用命令，以及提交摘要、重测受理与榜单事件。竞赛不能读取隐藏测试数据或创建评测快照。题库和提交评测通过 `CONTEST_SERVICE_ID=oj-contest` 发现竞赛事实接口。提交接收时间由提交评测服务产生，竞赛核对可信调用方和窗口；浏览器无法传入旧时间绕过截止。事实接口读取本地竞赛表，不回调调用者的公开详情接口。

既有 `oj-core` 认证兼容只用于下面明确选定的回退流程；正常配置不发现或调用旧核心。保留报名幂等、教师试做不上榜、隐藏优先并集、取消后赛题及榜单入口关闭、字段保护、重测范围、ICPC/IOI 与匿名榜单规则。取消状态仍可在公开列表和详情中查看。已有结束结果不因迁移自动开启新轮次。

## 构建与启动

从后端根目录构建：

```powershell
mvn -pl contest-service -am package
.\scripts\run-service.ps1 contest-service
```

可执行产物为 `contest-service/target/contest-service-1.0-SNAPSHOT-exec.jar`。使用 `.env.example` 配置独立竞赛数据库凭据、`INTERNAL_CONTEST_TOKEN`、网关转发令牌、共享 Redis 会话和 RabbitMQ；其他所有者配置同一竞赛内部令牌以认证调用。`/actuator/health/liveness` 不发起模型请求，`/actuator/health/readiness` 提供进程就绪检查。Windows 启动器支持 `-Port`、`-EnvFile` 和仅用于明确版本选择的 `-JarPath`。

## 离线切换

先完成已有 AI 调用及跨服务协调，保存上阶段 `036f5ac` 的旧核心 JAR 和私有环境文件，停止写入及应用。全库 schema/演示种子现位于 `database/`，仅迁移命令和测试使用，不包含在运行 JAR 中；各应用保持 `spring.sql.init.mode=never`。

准备 `scripts/migration.env.example` 的私有副本：管理员连接、四个新运行账号和旧 `CORE_DB_*` 账号均需显式填写。管理员只用于以下离线命令：

```powershell
python scripts/contest_service_database.py backup --env-file <私有迁移环境文件> --output <新的私有备份文件>
python scripts/contest_service_database.py migrate --env-file <私有迁移环境文件>
python scripts/contest_service_database.py grant --env-file <私有迁移环境文件>
```

`grant` 同时验证四个所有者的逐表读写权限、跨领域访问拒绝、无 DDL/角色/授权转授，以及旧核心的零表权限；`verify` 可单独复核。不会删除账号或业务数据。核对数量、ID、关键关系和历史结果后，以新私有配置启动四个业务应用、执行服务及网关；确认 Nacos 内不再依赖 `oj-core`。

## 保留增量的阶段回退

本阶段与 `036f5ac` 保持相同的数据库及事件格式。回退时停写并停止应用，执行本阶段入口的 `rollback-grants`，只把竞赛 10 表交还旧核心，并撤销新竞赛账号的表权限。不要调用题库或提交阶段的同名命令，它们的归属切换范围不同。

为回退准备独立私有应用配置：`CONTEST_ROUTE_URI=lb://oj-core`、`CONTEST_SERVICE_ID=oj-core`，并保留旧 `CORE_DB_*`、`INTERNAL_CORE_TOKEN` 以及原有其他账号。显式启动保存的旧核心 JAR：

```powershell
python scripts/contest_service_database.py rollback-grants --env-file <私有迁移环境文件>
.\scripts\run-service.ps1 contest-service -EnvFile <私有回退应用配置> -JarPath <保存的036f5ac旧核心JAR>
```

其他业务应用与网关也用该回退配置启动；它们通过显式指定的 `oj-core` 路由协作，没有自动降级。回退期间新增的竞赛、报名、提交和榜单事件全部保留。重新启用新竞赛应用时再次停写，执行本阶段 `grant`，恢复 `oj-contest` 的发现与路由配置，再启动新版。无需恢复旧备份或重算结束竞赛；不能用旧备份覆盖回退期间新增数据。

既有业务规则回归、真实服务协作、账号隔离与回退需要分别验证；跳过的外部模型或 Docker 场景不能记为通过。
