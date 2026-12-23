# CodingStarOJ

本仓库包含 Java 后端、Vue 3 前端和 Python AI Agent 的源码、测试、构建文件及公开配置模板。开发代理配置、工作流记录、私有运行配置、密钥和构建产物只保留在本地。

教师在管理后台布置作业，学生在「我的作业」查看已开始的任务。作业期间，同一学生的对应题目自动停用问答、推导练习和 WA 辅导，正常提交和自测不受影响。作业服务维护名单和时间，教练服务核对辅导资格，共用 Python Agent 中的 LangGraph 负责辅导。试点配置、数据流及验收步骤见[学生解题教练](back-end/CodingStarOJ/docs/student-coach.md)。

| 目录 | 内容 |
| --- | --- |
| `back-end/CodingStarOJ/` | Java 21、Spring Boot 4.0.8、Spring Cloud 2025.1.3 与 Maven 后端 |
| `front-end/` | Vue 3、TypeScript 与 Vite 前端 |
| `agent/` | Python 3.11+ AI 工作流、Milvus 检索与知识语料 |

## 开发约定

团队与开发代理共用 [.Codex 项目开发约定](.Codex/README.md)，按服务职责、接口与数据写入、评测恢复、前端与 Agent、验证交付查阅。

## 模块与分支

后端各模块的分层现状与待处理位置见[分层检查](back-end/CodingStarOJ/docs/module-layer-audit.md)。

| 模块 | 职责 |
| --- | --- |
| `pojo` | 实体、枚举、DTO 与响应数据 |
| `common` | 公共结果、异常、配置与判题工具 |
| `web-support` | 共享 Servlet 会话、安全过滤器与异常处理 |
| `user-service` | 独立用户服务：注册、登录、退出、当前身份与内部用户资料 |
| `contest-service` | 独立竞赛服务：竞赛、报名、发布协调、重测交接与事件榜单 |
| `problem-service` | 独立题库服务：题目、收藏标签、标程测试点、评测协调和两类 AI 任务审核 |
| `submission-service` | 独立提交评测服务：受理、可靠派发、评测保存、恢复和重测接收 |
| `service-clients` | 无 SQL 的认证服务客户端，复用身份、事实和执行协议 |
| `judge-api` | 微服务重构分支中的内部编译运行协议 |
| `judge-service` | 微服务重构分支中的独立 Docker 判题服务 |
| `assignment-service` | 教师布置、学生作业列表、作业限制与审计 |
| `coach-service` | 教练问答、WA 会话、辅导授权与任务 |
| `gateway` | 统一公开入口，路由用户、题库、竞赛、提交、作业和教练请求 |
| `judge-runner` | Docker 判题运行环境 |

`main` 保留业务基线，`refactor/microservices` 包含网关、Nacos 注册发现、用户、题库、竞赛、提交评测和判题执行服务。旧业务核心已退出正常部署，提交工作者可通过租约并行部署。Python Agent 独立运行；MySQL、Redis、Milvus、RabbitMQ 和 Docker 节点通过环境变量配置。

题库与竞赛已通过[领域访问接口](back-end/CodingStarOJ/docs/problem-contest-boundary.md) 协作，目录读取不携带隐藏测试集；[竞赛发布与引用协调](back-end/CodingStarOJ/docs/contest-coordination.md) 已使用持久操作、题目预留和幂等回执支持恢复。

## 构建与测试

需要 Java 21 和 Maven。从 `back-end/CodingStarOJ/` 运行：

```powershell
mvn clean verify
```

后端启动前先按[竞赛服务运行与迁移说明](back-end/CodingStarOJ/docs/contest-service.md) 显式迁移数据库并创建用户、题库、提交、竞赛四个按表隔离的运行账号，作业和教练服务共用[独立逻辑库，各自使用按表授权的账号](back-end/CodingStarOJ/docs/student-coach.md)。旧核心账号仅保留离线回退用途。全库管理 SQL 位于 `back-end/CodingStarOJ/database/`。此前的用户和提交边界见[用户服务说明](back-end/CodingStarOJ/docs/user-service.md)及[提交服务说明](back-end/CodingStarOJ/docs/submission-service.md)。应用启动不再自动建表或播种数据。推荐使用后端 `.env.example` 与启动脚本；IDE 私有配置可参考各模块 `application-dev.yml.example`，私有文件已被忽略。

普通提交现已绑定固定评测版本，排队和恢复时沿用原测试集与资源限制。迁移、内部契约、历史依据缺失及回退边界见[固定评测版本说明](back-end/CodingStarOJ/docs/fixed-evaluation.md)。

测试点与标程变更先保存不可变待生效版本，再为受理时关联的未结束竞赛统一开启新轮次。管理页面分别展示受理、生效和重测进度，故障恢复后自动继续。范围、内部协议与升级步骤见[版本变更与重测协调说明](back-end/CodingStarOJ/docs/versioned-rejudge.md)。

竞赛榜单通过提交事件构建所属投影，展示追赶、待评测、重建和同步异常状态；赛后持续核对最终结果。事件回放与教师重建见[事件榜单说明](back-end/CodingStarOJ/docs/leaderboard-events.md)。两类 AI 任务已通过 Outbox、RabbitMQ 和独立续租可靠交接，不确定模型请求不会自动重放；当前 39 张表的归属、恢复语义与离线升级见[AI 任务说明](back-end/CodingStarOJ/docs/durable-ai-tasks.md)。

提交通过数据库持久受理并由 RabbitMQ 派发，队列停机时在容量内显示“等待派发”，恢复后自动继续。部署、幂等、迁移与当前恢复边界见[可靠派发说明](back-end/CodingStarOJ/docs/durable-dispatch.md)。

运行中的提交由实例租约持有；基础设施故障有限重试，工作者退出后由其他实例接管过期任务。结果、测试点和结果事件按轮次及尝试标识原子保存。重试配置、原因查询与教师重试见[判题恢复说明](back-end/CodingStarOJ/docs/judge-recovery.md)。

普通判题和 AI 校验使用带任务、轮次和尝试关联的 v2 执行协议；完整响应超时或断连时报告远端状态不确定。双版本升级与期限配置见[执行协议说明](back-end/CodingStarOJ/docs/execution-protocol.md)。

判题容器带有部署归属、执行尝试和到期依据；执行服务重启后核对并回收本部署到期资源，Docker 故障时停止接收新执行。清理范围、诊断入口与配置见[执行资源恢复说明](back-end/CodingStarOJ/docs/execution-resource-recovery.md)。

题库已解题状态、AI 历史错误样本与竞赛榜单经提交事实接口读取，榜单按固定版本完整分页后计分。接口范围、失败语义与 HTTP 接线见[提交事实说明](back-end/CodingStarOJ/docs/submission-facts.md)。

当前依赖组合、升级适配、验证与回退见 [Boot 4 兼容基线](back-end/CodingStarOJ/docs/framework-baseline.md)。此前的 API 契约、只读数据核对与流程重放步骤保存在 [Boot 3.5 过渡说明](back-end/CodingStarOJ/docs/framework-transition.md)。

前端从 `front-end/` 运行：

```powershell
npm ci
npm run dev
# 类型检查与生产构建
npm run build
```

前端开发服务默认端口为 `5173`，`/api` 代理到 `http://localhost:8080` 的统一网关。

Python Agent 保留标准库 HTTP 服务，使用官方 Nacos Naming SDK 注册。从 `agent/` 创建隔离环境并安装锁定依赖：

```powershell
Copy-Item .env.example .env
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install --require-hashes -r requirements.lock
# 修改 .env 中的模型接口、模型名称及私有令牌
.\start-agent.ps1
```

也可以将变量导出到进程环境后，用该虚拟环境运行 `python -m codingstar_agent`。后台启停使用 `start-agent.ps1 -Action start|status|stop|restart`；PID 与日志保存在忽略的 `agent/.runtime/`。单元测试、Nacos、优雅下线和 Docker 配置见 [Agent 说明](agent/README.md)。

## 微服务重构分支的启动

完整业务演示、队列与执行故障、版本重测、AI 费用边界和逐项验收依据见[微服务整体验收](back-end/CodingStarOJ/docs/full-acceptance.md)。真实基础设施、受控模型和真实付费模型的结果分别记录。

保留历史数据的备份恢复、待判版本绑定、停写切换与兼容版本回退见[迁移与回退演练](back-end/CodingStarOJ/docs/migration-rehearsal.md)。回退保留当前数据库及新增业务写入；检查点、备份和凭据仅存本地。

各应用的后台启停、端口/PID 校验、独立诊断、任务日志关联、排空预算与基础设施持久卷见[应用运行与故障定位](back-end/CodingStarOJ/docs/service-runtime.md)。

先按[网关与 Nacos 运行说明](back-end/CodingStarOJ/docs/gateway-discovery.md) 部署注册中心，再按[竞赛服务运行与迁移说明](back-end/CodingStarOJ/docs/contest-service.md) 准备受限数据库账号和私有 `.env`。从后端目录构建后，分别启动下列 Java 服务：

```powershell
# 用户服务，默认端口 8084
.\scripts\run-service.ps1 user-service
```

```powershell
# 判题服务，默认端口 8081
.\scripts\run-service.ps1 judge-service
```

```powershell
# 竞赛服务，默认端口 8082
.\scripts\run-service.ps1 contest-service
```

```powershell
# 提交评测服务，默认端口 8083
.\scripts\run-service.ps1 submission-service
```

```powershell
# 题库服务，默认端口 8085
.\scripts\run-service.ps1 problem-service
```

```powershell
# 作业服务，默认端口 8088
.\scripts\run-service.ps1 assignment-service
```

```powershell
# 教练服务，默认端口 8087
.\scripts\run-service.ps1 coach-service
```

```powershell
# 统一网关，默认端口 8080
.\scripts\run-service.ps1 gateway
```

设置 `NACOS_ENABLED=true`、相同的 namespace/group 与 Nacos 应用凭据，并在需要调用判题的进程中设置相同随机 `JUDGE_SERVICE_TOKEN`。网关发现 `oj-user`、`oj-problem`、`oj-submission`、`oj-contest`、`oj-assignment` 和 `oj-coach`；发现模式下不回退固定地址。处理浏览器会话的 Servlet 业务应用使用相同 Redis 会话配置；内部调用分别配置 `INTERNAL_CONTEST_TOKEN`、`INTERNAL_PROBLEM_TOKEN`、`INTERNAL_SUBMISSION_TOKEN`、`INTERNAL_ASSIGNMENT_TOKEN` 和 `INTERNAL_COACH_TOKEN`。`INTERNAL_CORE_TOKEN` 仅用于明确选择的旧版本回退。题库默认跟随 `NACOS_ENABLED`，通过 LoadBalancer 发现 `oj-agent` 并携带 `AI_AGENT_TOKEN` 调用 Python；Java 不启动 Python 进程。仅单独调试时显式设置 `AI_AGENT_DISCOVERY_ENABLED=false` 和 `AI_AGENT_BASE_URL`。

判题服务通过 `JUDGE_DOCKER_HOST` 连接 Docker 节点，并使用 `codingstaroj/judge-runner:case-reuse-v1` 镜像。现有隔离开发环境若使用非回环地址的 HTTP Docker API，需要显式设置 `JUDGE_DOCKER_ALLOW_INSECURE=true`。数据库和服务令牌均通过私有环境设置，不写入提交。

## Docker 构建

在 Linux x86_64 判题节点或启用 Linux 容器的 Docker Desktop 上，从仓库根目录准备判题镜像。资产准备步骤需要联网，Docker 构建阶段使用离线包。CPython 固定为 3.12.16（Alpine 包 `3.12.16-r0`），新增的 APK 由 `judge-runner/python-apks.sha256` 锁定。为后续离线部署保留完整的 `judge-runner/assets/` 和基础镜像。

```powershell
python scripts/prepare-runner-assets.py
docker pull alpine:3.23@sha256:469c9ea410b9215eaee7976ba6c0639039b444be8e5d638f7abbada189971eb2
docker build --network none -t codingstaroj/judge-runner:case-reuse-v1 back-end/CodingStarOJ/judge-runner
python back-end/CodingStarOJ/judge-runner/check-python-runner.py
```

节点已安装 `codingstaroj/judge-runner:python3-v1` 时，可直接在仓库根目录运行以下增量构建，保留旧镜像。

```powershell
docker build --network none -f back-end/CodingStarOJ/judge-runner/Dockerfile.reuse -t codingstaroj/judge-runner:case-reuse-v1 back-end/CodingStarOJ/judge-runner
```

先在每个执行节点准备新镜像，再更新并重启 judge-service。若原来显式设置了 `JUDGE_DOCKER_IMAGE`，需同步切换到新标签。正式提交的连续测试点默认复用同一次尝试的运行容器。设置 `JUDGE_DOCKER_REUSE_CASES=false` 可恢复逐点新建。复用条件与验收见[执行协议](back-end/CodingStarOJ/docs/execution-protocol.md)和[耗时记录](back-end/CodingStarOJ/docs/judge-performance.md)。

节点已安装 `codingstaroj/judge-runner:python3-v1` 时，可直接在仓库根目录运行以下增量构建，保留旧镜像。

```powershell
docker build --network none -f back-end/CodingStarOJ/judge-runner/Dockerfile.reuse -t codingstaroj/judge-runner:case-reuse-v1 back-end/CodingStarOJ/judge-runner
```

先在每个执行节点准备新镜像，再更新并重启 judge-service。若原来显式设置了 `JUDGE_DOCKER_IMAGE`，需同步切换到新标签。正式提交的连续测试点默认复用同一次尝试的运行容器。设置 `JUDGE_DOCKER_REUSE_CASES=false` 可恢复逐点新建。复用条件与验收见[执行协议](back-end/CodingStarOJ/docs/execution-protocol.md)和[耗时记录](back-end/CodingStarOJ/docs/judge-performance.md)。

已有兼容的 Alpine x86_64 判题镜像（含 JDK 21、gcc、g++、运行身份和 `codingstar-sandbox`）时，可用 `python scripts/prepare-runner-assets.py --python-only`，并在构建命令加上 `--build-arg TOOLCHAIN_IMAGE=<已有镜像>`。验收脚本分别启动四个禁网容器，经 supervisor 运行三次 `pass` 和一次 A+B，检查输入 `2 3` 的输出并打印每次 CPU 微秒及三次启动的最大值。部署到独立 Docker 节点时，将同一镜像分发到每个节点后再启用 Python 提交。

从仓库根目录构建前端和 Agent：

```powershell
docker build -f front-end/Dockerfile -t codingstaroj/frontend .
docker build -f agent/Dockerfile -t codingstaroj/agent .
```

前端容器默认监听 `8080`，将 `/api/` 转发到同一 Docker 网络中的 `gateway:8080`；Windows 应用配合前端容器时需配置可达的网关上游。Agent 默认监听 `8001`，运行时通过 `--env-file agent/.env` 注入配置。根 `.dockerignore` 排除了私有配置和开发产物。

## 发布范围

Git 跟踪上述三个项目、`.Codex/` 中列入白名单的开发约定及根目录的 `.gitignore`、`.gitattributes`、`.dockerignore` 和 `README.md`。真实 `.env`、私有 Spring 配置、证书、IDE 配置、`.agents` / `.agnets`、`.ai-workflow`、本地文档、运行日志和构建目录均被忽略。新增配置应提供不含真实密码、令牌或私人服务地址的示例文件。
