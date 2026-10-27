# 独立题库服务

`problem-service` 独立构建并注册为 `oj-problem`，默认端口 8085。它拥有题目、标签、收藏、测试点、标程、不可变评测版本、竞赛使用预留和评测变更协调，以及 AI 输入生成和整题生成的任务、候选、调用审计与教师审核。竞赛、报名及榜单暂由 `server`（`oj-core`）承载。

## 请求与数据边界

前端地址不变。网关将 `/api/problems`、`/api/problem-tags`、`/api/admin/problems`、`/api/test-case-generations`、`/api/admin/problem-generations` 及其子路径转给 `oj-problem`。没有可用实例时返回 503，不转回核心。题库与用户、提交评测及竞赛使用认证 HTTP 协作；题库没有其他所有者的 Mapper，核心也不再包含题库运行代码或 Mapper。

核心通过题库目录和使用预留接口取得就绪、赛题页面、确认回执与榜单屏障；提交服务通过题库接口捕获、读取固定评测版本。题库校验竞赛可见性时，读取自己的保守预留并查询竞赛事实；必要依赖失败时不将题目视为公开。没有跨表 SQL 回退。已有 [版本变更协调](versioned-rejudge.md) 和 [竞赛协调](contest-coordination.md) 继续工作，旧的终态重测 Outbox 仍由核心负责排空。

仍共用 MySQL 数据库。四个不同的运行账号分别拥有用户 1 张表、题库 15 张表、提交评测 10 张表和核心中的竞赛 6 张表，总计 32 张表。账号只有所属表 DML，没有 DDL、跨表授权或管理员权限。普通 JAR 只供核心中的跨领域回归测试依赖，题库可执行 JAR 与核心可执行 JAR 互不包含对方的业务实现。

## AI 行为与本阶段范围

Java 题库通过 `X-Agent-Token` 调用 Python 的 `/v1/input-spec/extract`、`/v1/test-cases/generate`、`/v1/problems/generate` 和 `/v1/problems/repair`。Python 的模型及 Milvus 客户端保持独立，Java 不启动 Python 子进程，也不向 Python 授予业务表或浏览器会话权限。

保留现有字段白名单、响应体积、工作流审计、输入结构和候选版本检查。AI 测试输入经权威标程执行形成答案，教师确认后才能提升为测试点；整题候选通过 validator、标程及独立程序的执行验证后进入审核。发布是独立命令，只能确认当前已验证版本；过期版本、非法候选包与标程不一致均不能发布。生成不直接公开题目。

本项保留既有有界执行器、启动恢复和租约行为。AI Outbox、可靠派发、统一预算、不确定结果恢复，以及 Python 的 Nacos 生命周期属于后续任务。当前微服务模式下的 Java 题库已独立注册，Python 仍使用显式 Agent 地址；不要将本次拆分描述为上述 AI 可靠性和 Python 发现能力已经完成。

## 构建与 Windows 启动

迁出后首次执行干净构建，清除旧 `target` 中的题库类及 XML；后续可只构建题库及其共享库：

```powershell
mvn clean package
mvn -pl problem-service -am package
./scripts/run-service.ps1 -Service problem-service
```

可执行文件为 `problem-service/target/problem-service-1.0-SNAPSHOT-exec.jar`，普通 JAR 不是独立应用。启动脚本读取被忽略的后端 `.env`，使用 `PROBLEM_DB_*` 和 `INTERNAL_PROBLEM_TOKEN`。用户、核心、提交服务也必须配置同一个题库调用方令牌，以认证 `oj-problem`；不要把它复用为网关、Agent 或执行令牌。所有业务应用使用相同 Redis 会话参数，各自重新校验用户身份。

正常演示启动用户、核心、执行、题库、提交服务及网关。Nacos 开启时，各 Java 客户端按服务名发现；关闭发现调试时，显式设置相应 `*_SERVICE_BASE_URL`。应用的 `/actuator/health/liveness` 与 `/actuator/health/readiness` 不请求模型；教师 AI 健康入口会执行已有的受控能力检查。

## 离线迁移与阶段回退

先保存迁出前的核心和网关 JAR。停止新任务受理，等待正在调用模型或验证的 AI 任务结束；停止旧核心写入者，保存私有备份。迁移使用独立管理员环境文件，包含 `MYSQL_*`、`MIGRATION_DB_*` 及四组不同的 `USER/CORE/SUBMISSION/PROBLEM_DB_*`。密码和备份不提交。

```powershell
python scripts/problem_service_database.py backup --env-file <私有迁移环境文件> --output <新的私有备份路径>
python scripts/problem_service_database.py migrate --env-file <私有迁移环境文件>
python scripts/problem_service_database.py grant --env-file <私有迁移环境文件>
python scripts/problem_service_database.py verify --env-file <私有迁移环境文件>
```

本阶段没有新增业务表或重新导入业务行。迁移沿用显式 schema 和使用事实核对，再按所属表切换权限。`migrate` 与授权可重复；`--seed-demo` 只适用于全新的隔离验证库。核对已有业务数量、ID、题目与 AI 候选关系、评测版本及结果，再启动新应用。应用自动初始化保持关闭。

阶段回退保留用户、提交和执行服务：先停写并关闭新题库、核心、提交客户端及网关，确认所有协调已完成和 AI 在途调用已结束，再运行 `rollback-grants`、`verify-rollback`。此模式仅把题库表归还迁出前核心，禁用题库账号数据权限；提交表仍归提交服务。使用保存的旧核心和旧网关 JAR，设置 `PROBLEM_ROUTE_URI=lb://oj-core`、`PROBLEM_SERVICE_ID=oj-core` 和对应地址；旧核心使用本地题库目录/使用实现，`CORE_PROBLEM_CATALOG_HTTP_ENABLED`、`CORE_PROBLEM_USE_HTTP_ENABLED`、`CORE_CONTEST_FACTS_HTTP_ENABLED` 设为 `false`。重新启动提交服务以使题库目标配置生效。

重新切回时停止旧写入者，运行 `migrate`、`grant`、`verify`，恢复当前 JAR、`PROBLEM_ROUTE_URI=lb://oj-problem`、`PROBLEM_SERVICE_ID=oj-problem` 和题库地址，再启动相关客户端。两种切换均不恢复旧备份覆盖现库，不删除新写入；不得同时运行两个题库写入所有者。此后应使用本页的四账号管理入口，早期 `submission_service_database.py` 的三账号授权对应迁出前基线。
