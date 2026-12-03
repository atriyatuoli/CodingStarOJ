# Spring Boot 3.5 过渡与回归基线

对应 [Gitee IKP8JB](https://gitee.com/atriyatuoli/coding-star-oj/issues/IKP8JB)。实施日期：2026-10-20；起点：`6d77b7c`，分支：`refactor/microservices`。本项为后续 Boot 4 升级提供可运行的过渡版本，不拆分业务服务。

## 依赖基线

| 组件 | 升级前 | 本次基线 |
| --- | --- | --- |
| Java | 21 | 21 |
| Spring Boot | 3.3.5 | 3.5.16 |
| Spring Framework | 6.1.14 | 6.2.19，由 Boot BOM 管理 |
| Jackson | 2.17.2 | 2.21.4，由 Boot BOM 管理 |
| springdoc | 2.6.0 | 2.8.17 |
| Lombok | 处理器 1.18.30，依赖 1.18.34 | 处理器与依赖均由 Boot BOM 解析为 1.18.46 |
| MyBatis-Plus | 3.5.9 | 3.5.9 |
| MapStruct | 1.6.3 | 1.6.3，保留 `lombok-mapstruct-binding` |

Boot 补丁已从 [官方文档](https://docs.spring.io/spring-boot/3.5/reference/index.html)和 Maven Central 核实；springdoc 采用[官方矩阵](https://springdoc.org/v2/#what-is-the-compatibility-matrix-of-springdoc-openapi-with-spring-boot)列出的 Boot 3.5 / springdoc 2.8 组合。Lombok 的注解处理器版本使用现有 Maven Compiler 3.13 的依赖管理能力，避免与编译依赖分别锁定。

升级先运行新增的 `FrameworkCompatibilityTests`，在原 Boot 3.3.5 上通过 5 项。仅更改 Boot 后，OpenAPI 测试实际复现 `ControllerAdviceBean(Object)` 的 `NoSuchMethodError`，响应从 200 变为 500；升级 springdoc 后修复。随后补充文档版本断言，捕获新 springdoc 默认生成 3.1.0 的变化，通过 `springdoc.api-docs.version=OPENAPI_3_0` 保留原 3.0.1 格式。

## 公开契约

继续使用 `Result` 的 `code`、`message`、`data` 包装。正常业务结果的 `code=200`；提交受理的 HTTP 状态仍为 202，新建竞赛仍为 201。异常响应继续使用原 HTTP 状态和包装，客户端错误不变成 500。

数值型用户、提交、竞赛 ID 保持 JSON 数字，题目标识与 AI 任务、候选 ID 保持字符串。`LocalDateTime` 继续输出 ISO 本地日期时间字符串，例如 `2026-10-20T12:34:56`；枚举保持 `CPP17`、`FINISHED`、`ACCEPTED` 等名称。兼容测试同时覆盖大于 JavaScript 安全整数范围的现有 Long 编码，防止本次升级擅自改变表示方式。

现有 12 个控制器的路由映射、DTO、VO、Mapper XML、建表与种子脚本均未因过渡修改。代表性回归入口为：

| 流程 | HTTP 入口 |
| --- | --- |
| Cookie 登录、当前身份、退出 | `/api/auth/login`、`/api/auth/me`、`/api/auth/logout` |
| 题目查询 | `/api/problems/a-plus-b` |
| 普通与竞赛提交、查询结果 | `/api/submissions`、`/api/submissions/{id}` |
| 竞赛创建、发布、报名、榜单 | `/api/admin/contests`、`/api/admin/contests/{id}/publish`、`/api/contests/{id}/registration`、`/api/contests/{id}/leaderboard` |
| AI 候选生成、草稿与教师晋升 | `/api/problems/{key}/test-case-generations`、`/api/test-case-generations/{id}`、`/save-draft`、`/promote` |
| 存活和接口文档 | `/api/health`、`/v3/api-docs` |

新增的框架测试使用 Boot 实际配置的 MVC、Jackson 和 springdoc。原应用上下文测试只在数据库边界使用拒绝连接的测试 DataSource，并禁止 SQL 初始化，避免 `mvn test` 对开发数据库执行启动恢复；真实数据库与判题验证单独进行。

## 数据基线

在应用启动前，对原库的 16 张业务表只读采集数量、主键范围与键摘要，并核对提交、测试点、竞赛、报名的关键引用。另对单事务、按主键排序的逻辑导出计算 SHA-256，仅保存摘要，不把业务行写入版本库。具体数量、主键和运行日志只保存在被 Git 忽略的仓库根 `.runtime/implement-ticket-01/`。

可重复使用 `scripts/capture-data-baseline.sql`。它只执行只读一致性快照和查询，不执行建表、插入或重置。以下命令从仓库根运行，连接变量沿用本机私有配置：

```powershell
New-Item -ItemType Directory -Force .runtime/data-baseline | Out-Null
$previousMysqlPwd = $env:MYSQL_PWD
try {
    $env:MYSQL_PWD = $env:MYSQL_PASSWORD
    $mysqlArgs = @('--protocol=TCP', "--host=$env:MYSQL_HOST", "--port=$env:MYSQL_PORT",
        "--user=$env:MYSQL_USER", '--batch', '--skip-column-names', $env:MYSQL_DATABASE)
    Get-Content -Raw -Encoding UTF8 back-end/CodingStarOJ/scripts/capture-data-baseline.sql |
        mysql @mysqlArgs | Set-Content -Encoding UTF8 .runtime/data-baseline/before.tsv
    if ($LASTEXITCODE -ne 0) { throw 'Database baseline capture failed' }
} finally {
    $env:MYSQL_PWD = $previousMysqlPwd
}
```

升级后保存为 `after.tsv`，用 `Compare-Object` 比较。键摘要用于辅助核对，不能替代完整数据校验；本次还比较逻辑导出的 SHA-256。SQL 与数据初始化文件的源码哈希也应相同。不要运行旧的数据库重建脚本来验证框架兼容性。

## 构建与流程重放

Java 从 `back-end/CodingStarOJ/` 执行：

```powershell
mvn clean verify
mvn -pl server -am -Dtest=FrameworkCompatibilityTests -Dsurefire.failIfNoSpecifiedTests=false test
```

Vue 从 `front-end/` 执行 `npm run build`；Python 从 `agent/` 执行 `python -m unittest discover -s tests -v`。现有登录、题目、竞赛、提交、AI 服务测试及 Java↔Agent、Java↔执行服务的 HTTP 契约测试继续参与 reactor 回归。

`scripts/compatibility_smoke.py` 只依赖 Python 标准库，提供可重复的公共 API 流程重放。使用一次性空 MySQL 库、独立的空 Redis 逻辑库和已有判题镜像；核心的连接必须指向测试库。保留原业务库，不在其上运行这套会写入题目候选、竞赛和提交的检查。

Agent 桩和核心设置相同的临时 `AI_AGENT_TOKEN`；判题服务和核心设置相同的临时 `JUDGE_SERVICE_TOKEN`。令牌通过各终端的进程环境传入。以下命令均从后端根目录执行：

```powershell
# 终端 1：仅在回环地址提供固定候选，不调用真实模型。
python scripts/compatibility_smoke.py serve-agent --port 18001
```

```powershell
# 终端 2：JUDGE_DOCKER_HOST、镜像及认证沿用私有运行配置。
java -jar judge-service/target/judge-service-1.0-SNAPSHOT.jar --server.address=127.0.0.1 --server.port=18081
```

```powershell
# 终端 3：先设置一次性数据库和空 Redis 逻辑库的私有连接配置。
$env:JUDGE_SERVICE_BASE_URL = 'http://127.0.0.1:18081'
$env:AI_AGENT_BASE_URL = 'http://127.0.0.1:18001'
java -jar server/target/server-1.0-SNAPSHOT.jar --server.address=127.0.0.1 --server.port=18080
```

在另一个终端通过 `SMOKE_TEACHER_PASSWORD`、`SMOKE_STUDENT_PASSWORD` 设置测试库 `data.sql` 演示账号的密码，再运行：

```powershell
python scripts/compatibility_smoke.py verify-api --base-url http://127.0.0.1:18080
```

脚本检查 Cookie 登录、题目查询、C++17 普通提交、AI 输入候选生成与 Java 校验、草稿与教师晋升、ICPC 竞赛发布与报名、Java21 竞赛提交、榜单查询和退出后 401。预期输出只包含通过的检查名称；密码、Cookie、源码与隐藏答案不进入输出。

流程使用现有 `a-plus-b` 演示题。每次重放使用新的测试库，避免固定候选与上次已晋升的测试点重复。检查完成后停止本次启动的进程并删除本次创建的测试库；测试缓存留在独立逻辑库，按既有 TTL 到期。

## 本次验收与回退

| 检查 | 2026-10-20 实测结果 |
| --- | --- |
| Java reactor `mvn verify` | 456 项：453 通过、3 项显式启用的真实环境测试跳过，0 失败、0 错误；两个可执行 JAR 打包成功 |
| Vue `npm run build` | 类型检查与生产构建通过；保留现有大包提示 |
| Python Agent `unittest discover` | 119 项通过 |
| 公共 API 重放 | 上述完整流程通过；C++17、Java21 经真实判题服务和 VM Docker 得到 ACCEPTED |
| AI 候选审核 | 固定 HTTP 桩返回候选；Java 的结构校验、真实标程执行、草稿保存与教师晋升通过，没有付费模型调用 |
| 数据与路由比较 | 原库 16 表摘要、7 组关键关系和逻辑导出 SHA-256 前后一致；12 个控制器映射、原有 SQL 和 Mapper XML 哈希一致 |
| 隔离和清理 | 核心、判题 JAR 在回环测试端口运行；使用独立 Redis 逻辑库；本次测试进程已停止、一次性 MySQL 库已删除 |
| 判题包边界 | 判题 JAR 没有 MySQL 驱动、MyBatis 核心或 Redis 运行时依赖 |

真实模型、Milvus 检索、整题生成链路和 Compose 容器部署未在本项实测，继续单独验收；固定 HTTP 候选通过不代表上述外部链路已经通过。默认跳过的 3 项 opt-in 测试与实际 HTTP 流程重放分别记录，不把后者计入 JUnit 的通过数量。

应用仍通过原有 `java -jar` 方式启动。本项没有修改数据库迁移、种子或业务规则；回退时停止升级后的业务核心，撤销本 ticket 的实现提交并重新打包，避免两个版本同时启动并执行任务恢复。后续 Boot 4 / Cloud 升级属于 [IKP8JD](https://gitee.com/atriyatuoli/coding-star-oj/issues/IKP8JD)。
