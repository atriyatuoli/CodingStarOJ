# Windows 应用启停与故障定位

当前部署方式为 Windows 运行应用、虚拟机运行基础设施。八个 Java 应用、Python Agent 和前端可以分别构建、启动、停止和重启。应用不负责拉起自身；脚本负责人工重启，基础设施容器使用 Compose 的重启策略。

## 从公开模板准备

需要 Java 21、Maven、Node.js/npm、Python 3.11+、Windows PowerShell 5.1，以及可连接的 MySQL、Redis、Nacos、RabbitMQ 和 Docker 判题节点。启用 RAG 时还需要 Milvus。

1. 按[竞赛服务迁移说明](contest-service.md)离线迁移数据库，配置四个只能访问所属表的运行账号。再按[作业与教练部署说明](student-coach.md#部署与试点)为作业、教练分别配置运行账号。正常启动不会建表、迁移、播种或修改账号权限。
2. 将后端 `.env.example`、`agent/.env.example`、`front-end/.env.example` 分别复制为同目录的 `.env`。填入自己的地址与私有凭据，Java/Python 的 Nacos 命名空间、分组、服务名和调用令牌必须匹配。
3. 后端额外填写独立的 `RUNTIME_TOKEN`，至少 24 个可打印 ASCII 字符。可用密码管理器生成随机值；不要复用模型或服务调用密钥。默认 `JAVA_MAX_HEAP_MB=256`、`RUNTIME_DRAIN_SECONDS=30`，范围分别为 64–4096 MB、1–60 秒。
4. 前端只配置公开的代理目标。任何 `VITE_*` 变量都可能进入浏览器构建，禁止放入凭据。

脚本按字面值读取 `KEY=VALUE`，不执行变量替换或 shell 表达式；带空格的值可用一对引号包裹。私有 `.env`、`.runtime/`、PID 文件及日志都已忽略。运行材料均位于三个公开项目目录，需保留本仓库目录结构以复用 `scripts/runtime-process.ps1`。

## 独立构建与启停

| 应用 | 默认端口 | 启动脚本（相对仓库根目录） |
| --- | ---: | --- |
| 网关 | 8080 | `back-end/CodingStarOJ/scripts/run-service.ps1 gateway` |
| 判题执行 | 8081 | 同上，参数 `judge-service` |
| 竞赛 | 8082 | 同上，参数 `contest-service` |
| 提交评测 | 8083 | 同上，参数 `submission-service` |
| 用户 | 8084 | 同上，参数 `user-service` |
| 题库及 AI 任务 | 8085 | 同上，参数 `problem-service` |
| 学生教练 | 8087 | 同上，参数 `coach-service` |
| 独立作业 | 8088 | 同上，参数 `assignment-service` |
| Python Agent | 8001 | `agent/start-agent.ps1` |
| Vite 开发前端 | 5173 | `front-end/run-frontend.ps1` |

启动作业功能需要用户和题库服务。教练功能另需作业服务实时核验限制。若作业查询不可用，辅导入口暂停，正常提交和判题可继续。

从仓库根目录执行以下命令。

```powershell
# 独立构建；Java 同时构建所需库模块并重建 JAR，部署包构建跳过测试。
.\back-end\CodingStarOJ\scripts\run-service.ps1 problem-service -Action build
.\agent\start-agent.ps1 -Action build
Push-Location front-end
npm ci
Pop-Location
.\front-end\run-frontend.ps1 -Action build

# 所有 Java 服务采用同一套动作；一次仅操作指定服务。
.\back-end\CodingStarOJ\scripts\run-service.ps1 problem-service -Action start
.\back-end\CodingStarOJ\scripts\run-service.ps1 problem-service -Action status
.\back-end\CodingStarOJ\scripts\run-service.ps1 problem-service -Action diagnose
.\back-end\CodingStarOJ\scripts\run-service.ps1 problem-service -Action logs
.\back-end\CodingStarOJ\scripts\run-service.ps1 problem-service -Action stop
.\back-end\CodingStarOJ\scripts\run-service.ps1 problem-service -Action restart

.\agent\start-agent.ps1 -Action start
.\agent\start-agent.ps1 -Action diagnose
.\agent\start-agent.ps1 -Action logs
.\agent\start-agent.ps1 -Action stop
.\front-end\run-frontend.ps1 -Action start
.\front-end\run-frontend.ps1 -Action diagnose
.\front-end\run-frontend.ps1 -Action stop
```

先启动判题、用户、提交、题库、竞赛、Agent，最后启动网关和前端，有助于减少启动期间的暂时不可用。依赖恢复后可以重新运行 `diagnose`。前台运行仍可用默认 `serve`；前台实例不写受管 PID 文件，应在原终端停止。

Java 和前端通过 `-Port` 覆盖端口；Python 使用所选 `-EnvFile` 的 `AGENT_PORT`。Java、Python 可选择不同的私有 `-EnvFile`；Java 还支持 `-JarPath`。Java/前端可用 `-RuntimeDirectory` 隔离本地状态，默认分别保存在后端和前端 `.runtime/`；Python 默认按端口保存到 `agent/.runtime/agent-<port>/`。

`start` 等待端口、进程身份及就绪信息，超时或失败返回非零并保留状态供诊断。`status` 输出 JSON；`diagnose` 在未就绪、注册不可确认、依赖不可用或业务诊断失败时返回非零。`DISABLED` 表示显式关闭发现，仅适用于直接连接调试；正常微服务部署应看到 Java 的 `DISCOVERED` 和 Python 的 `ACKNOWLEDGED`。

状态同时核对 PID、精确启动时间、启动命令及端口拥有者。Python 还识别 Windows 虚拟环境启动器的直接子进程。端口被其他程序占用时显示 `UNMANAGED` 并拒绝停止。PID 文件不作为单独的停止依据。每次启动生成新日志文件，重启保留此前日志；定期按需归档删除本地旧日志。

前端脚本运行 Vite 开发服务，复用原代理配置；生产静态托管由部署者另行配置。`VITE_API_TARGET` 可覆盖默认网关地址。前端 `readiness=UP` 仅说明 HTML 可访问，后端可用性需要网关和业务验证。

## 进程、注册与业务状态

| 层次 | Java | Python | 能说明什么 |
| --- | --- | --- | --- |
| 进程及端口 | CLI 的 `process/pid/listenerOwned` | 同左 | 是否为脚本拥有的进程，端口是否由该进程监听 |
| 存活 | `/actuator/health/liveness` | `/health` | 进程能响应；不检查付费模型 |
| 接收流量 | `/actuator/health/readiness`、`readiness` | `/ready`、`ready/draining` | 当前是否接受工作；Java 的探针组以各服务配置为准 |
| 注册 | `registration.state` | `registration` | Java 通过 DiscoveryClient 找到自己的地址和端口；Python 为官方 SDK 初始注册确认及当前连接状态，不代表所有客户端缓存已同步 |
| 依赖 | `dependencies` | 生成请求/独立维护命令 | Java Actuator 整体健康状态，仅公开状态码；具体依赖范围由该服务已有健康贡献者决定 |
| 所属业务诊断 | `business` | `activeRequests/requests` | Java 仅查询所属表的安全摘要；`AVAILABLE` 说明这些查询成功，不保证所有业务操作成功 |
| 模型能力 | 管理员显式探测 | `modelCapability=NOT_CHECKED` | 启停、状态、注册和就绪不会调用模型、初始化配额或同步知识库 |

Java 受管启动启用本地运维入口：`GET /actuator/codingstar`、`GET /actuator/metrics[/名称]`、`POST /actuator/shutdown`。访问必须同时满足回环地址和 `X-Runtime-Token`；停止还需当前 `X-Runtime-Instance`。默认未启用的实例拒绝这些入口。过滤器使用真实连接地址，不信任转发头；网关不会将运维头转发到业务服务。`env`、堆转储、配置、映射等其他管理端点始终不在许可范围内，健康接口不公开明细。

Python `GET /v1/runtime` 使用现有 `X-Agent-Token`，只返回进程身份、注册与排空状态，以及固定业务路由的状态码计数和累计耗时。与 Agent 业务协议一样，只应在可信内部网络访问。受管启动默认监听回环地址。

## 按提交或 AI 任务定位

浏览器响应携带安全的 `X-Request-Id`。网关和 Java 内部 HTTP 客户端沿用该编号；异步工作者生成新请求编号，并在同一条日志中记录任务、尝试和实例作为连接点。日志只记录可信路由模板/网关路由名，避免原始路径、查询字符串、请求体、提示词和代码内容。

```powershell
# 替换为实际的 submissionId 或 generationId。
.\back-end\CodingStarOJ\scripts\run-service.ps1 submission-service -Action trace -Task 123
.\back-end\CodingStarOJ\scripts\run-service.ps1 submission-service -Action logs -Task 123
.\back-end\CodingStarOJ\scripts\run-service.ps1 problem-service -Action trace -Task <generationId>
.\back-end\CodingStarOJ\scripts\run-service.ps1 problem-service -Action logs -Task <generationId>
.\agent\start-agent.ps1 -Action logs -Query <generationId>
```

`trace` 返回当前运行实例与持久化任务的白名单字段，不返回学生身份、源码、隐藏输入、编译信息、完整提示词、原始模型响应或人工重试原因。

- 提交链路：HTTP 请求编号 → `submission.admission.staged` → 提交 ID → `judge.attempt` 的任务 ID、轮次、尝试、owner、实例、新请求编号 → 执行服务同编号的 HTTP 日志。`staged` 只表示事务内已暂存；HTTP 202 和持久化查询才是受理依据。工作者结束日志也不代替最终判题结果。
- AI 链路：任务 ID → `ai.attempt` 的尝试与 fencing → `ai.stage` 的阶段、`aiRequest`、请求编号及耗时 → Python JSON 日志中的 `task/attempt/aiRequest/requestId/instance`。`last_request_id` 为最近模型阶段的请求 UUID，`owner` 为历史持有者，不能当成当前运行实例。
- 竞赛：`contest-service -Action trace -Task <contestId>` 查询当前投影检查点。观察 `source_sequence/applied_sequence/source_pending/checked_at`，并结合公开榜单的同步状态判断；未核实来源时不能当作最终榜单。

`logs` 只读取最近日志尾部（带筛选时每文件最多 500 行），查找较早的任务应在受保护的本地日志归档中检索。请求编号只用于追踪，不授予权限。

## 积压、恢复和耗时

| 观察量 | 入口与含义 |
| --- | --- |
| 等待派发 | 题库/提交 `business.handoff.waitingDispatch/oldestCreatedAt`；数据库中的待交接任务数量和最早创建时间 |
| 判题重试/恢复 | 提交 `business.events` 中的持久审计事件计数，如 `RETRY_SCHEDULED`、`EXPIRED_BEFORE_START`；`expiredLeases` 为当前过期执行租约 |
| AI 恢复 | 题库 `business.recovery` 的重复领取、人工重试和当前过期租约；`codingstar.ai.recoveries` 按 `READY/UNCERTAIN/EXHAUSTED` 记录本进程已提交的租约恢复动作 |
| 阶段耗时 | `codingstar.ai.stage.duration` 按固定阶段及结果聚合；`business.stageTimings` 为数据库已保存的阶段 count/sum/max，`task.stages` 为最近 20 条安全阶段记录 |
| 429 | Java `http.server.requests` 的 `status=429` 及请求日志；Python `requests` 中对应固定路由、状态码的 `count/durationMs`。Python 的累计耗时包括拒绝请求 |
| 榜单落后 | 竞赛 `business.projection` 的 `unverified/observedLag/observedPending/rebuilding/syncErrors/oldestCheckAt`；已有 `codingstar.leaderboard.*` 计时器记录应用与回放 |
| HTTP 与执行耗时 | 框架 `http.server.requests`，Java/Python 请求日志的 `durationMs`，`judge.attempt.finished` 的尝试经过时间 |

Java `GET /actuator/metrics` 可列出当前进程已注册的指标名称，按名称读取和筛选。没有发生过的阶段/恢复操作可能尚未注册。Micrometer 和 Python 请求计数在重启后清零；数据库摘要跨重启保留。指标标签只使用固定阶段、结果和路由，不将任务、用户、请求或实例 ID 放入指标标签。

状态查询使用受限数据库账号，查询超时设为两秒；汇总为当前全表统计，适合本阶段演示规模，大数据量部署应再设计分页采样或专门指标。故障时摘要返回 `UNAVAILABLE`，不输出 SQL、连接串或异常文本。`identityOnly=true` 只返回进程身份，停止服务不依赖数据库、注册中心或健康汇总成功。

## 正常下线与故障处理

Java `stop` 通过 Spring Boot 自带的优雅关闭停止 HTTP 接收。AI/判题工作者停止领取新任务，在 `RUNTIME_DRAIN_SECONDS` 内等待已开始任务；此阶段仍续租。随后关闭线程池和本地资源。超出排空预算不承诺远端已经取消：判题按租约及轮次围栏恢复，可能已接受的 AI 模型调用保持不确定，不能自动重放。详见[判题恢复](judge-recovery.md)和[AI 任务](durable-ai-tasks.md)。Spring 的关闭预算按生命周期阶段计算，CLI 的 `-WaitSeconds` 应留出 HTTP 和工作者等阶段余量，默认 90 秒。

Spring 在关闭事件中会提前取消 `@Scheduled` 任务，Nacos 的下线等待也可能早于生命周期停止阶段。因此工作者在所属应用的关闭事件开始时就停止领取并启动独立续租，按原周期调用同一套围栏续租操作；排空预算从该事件计算，完成或超时后关闭临时调度器。子上下文关闭不会触发整个工作者下线，数据库续租失败不会延长预算。

Python 通过实例专属停止文件触发已有的退订、拒绝新请求、等待在途和 SDK 关闭流程；超过 `AGENT_SHUTDOWN_GRACE_SECONDS` 后以已定义的非零退出结束，不能据此确认远端模型已停止。前端通过实例停止文件调用 Vite `close()`，十秒超时后非零退出。

脚本超时保留进程状态并报错，不自动强杀 PID、不自动循环重启。启动中没有可验证管理端口的 Java 进程需要先查看日志；不能通过猜测端口或删除 PID 文件证明已停止。

| 现象 | 排查顺序 |
| --- | --- |
| 有 PID、无端口 | `logs` 查看配置校验/启动失败；端口冲突先找真正拥有者 |
| 存活但未注册 | Nacos 地址、鉴权、命名空间/分组、gRPC 端口、通告 IP；注册成功也不保证业务依赖正常 |
| 已注册但依赖 DOWN | 数据库账号及迁移、Redis、RabbitMQ、Docker；结合该服务协议诊断，修复后重跑 `diagnose` |
| 等待派发增长 | 检查 RabbitMQ/vhost/权限和发布者；任务已持久化，容量内继续受理，恢复后自动交接 |
| 租约过期或重试增长 | 按 task/round/attempt 查执行服务与 Docker 状态；不要把编译错误、超时或答案错误当基础设施重试 |
| AI UNCERTAIN | 先核对模型平台完成情况与配额占用；按既有明确确认流程人工重试 |
| 429 增长 | 查看队列容量、用户待处理数、Agent 并发或模型配额；扩容前核对跨副本总预算 |
| 榜单落后 | 查询检查点时效、消息交接和回放；来源未核实/仍有待评测时保留同步提示 |

## 基础设施持久化与资源

| 组件 | 必须持久化的容器路径 | 当前材料/限额 |
| --- | --- | --- |
| MySQL | `/var/lib/mysql` | 复用已有卷；按数据量单独预算，迁移前保留备份 |
| Redis | `/data` | 复用已有持久化与密码配置；会话可失效重登，但不随意清空配额/协调键 |
| Nacos | `/home/nacos/data`、`/home/nacos/logs` | `infra/nacos/compose.yml`：1 GiB、1 CPU，堆 512 MiB，命名卷 |
| RabbitMQ | `/var/lib/rabbitmq` | `infra/rabbitmq/compose.yml`：512 MiB、1 CPU、256 PID，core=0，命名卷及日志轮转 |
| Milvus | `/var/lib/milvus`（以及所用部署模式的元数据/对象存储） | 复用已有部署，备份数据及对应配置；Java/Python 启停不创建索引、不更改卷 |
| 判题 Docker 节点 | 业务应用无持久判题工作目录 | 单次容器已有 CPU/内存/PID/网络约束及归属标签，见[资源恢复](execution-resource-recovery.md) |

用 `docker inspect` 的 `Mounts` 和 `HostConfig` 核对实际卷、资源限制和退出状态，不输出 `Config.Env`。已有 MySQL/Redis/Milvus 的实际部署应先核实，不能从路径表推断已经正确挂载。不要执行会删除已有卷的 `compose down -v`。

Nacos、RabbitMQ 已设置 `restart: unless-stopped`、健康检查和日志轮转。重启策略在进程退出后生效；容器仅变成 `unhealthy` 时 Docker 不会因此自动重启。基础设施全部放在虚拟机后，应按整机负载核对总内存；Java 的 `-Xmx` 也只约束堆，整个进程还有线程栈、直接内存及元空间开销。
