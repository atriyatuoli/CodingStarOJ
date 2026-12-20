# 独立提交评测服务

提交详情与最近提交的 `evaluatedCaseCount` 为已记录结果的测试点数，`passedCaseCount` 为其中通过的数量。学生的 `cases` 始终为空数组，包括公开样例。只有教师收到逐点详情。题面公开样例与自测接口保持原有行为。

`submission-service` 是可独立构建、启动的 `oj-submission`，默认端口 8083。它承接原 `/api/submissions` 及其详情、个人分页、执行诊断和教师重试接口；前端仍使用相同的 `/api/...` 地址，由网关按 Nacos 注册实例路由。用户服务 8084、业务核心 8082、执行服务 8081 和网关 8080 保持各自职责，Python Agent 仍由题库调用。

提交评测的派发、租约、有限重试、旧轮次隔离和结果写入复用原有实现。共享客户端位于普通 Maven 模块 `service-clients`，包含用户身份、题目评测版本、竞赛事实、提交事实及执行协议；其中没有 SQL。提交服务运行时不依赖 `server`，核心仅在跨领域测试中依赖提交模块的普通 JAR。

## 数据与身份边界

仍共用原 MySQL 数据库，按表分配专用账号，不声称已经分成独立数据库。提交服务拥有提交、测试点结果、容量锁、判题任务、执行审计、结果 Outbox 及重测接收/顺序控制数据；核心不能读取或修改这些表。用户服务仅拥有 `oj_user`，核心保留题库、竞赛、AI 等所属表及竞赛重测交接表。

对题目、竞赛、用户均通过认证 HTTP 接口取事实，不包含本地 SQL 回退。题目数据继续按固定版本获取，客户端验证身份、结构、完整响应期限和快照散列，支持原有大型测试集。历史普通提交缺失评测依据时仍失败关闭；历史竞赛路径通过受控快照读取当前资料，保留 `LEGACY` 标记，未把历史成绩伪造成固定版本。

浏览器 Cookie 与 CSRF 使用原 Redis 会话命名空间，所有应用必须配置相同会话参数和网关转发凭据。提交服务用独立的 `INTERNAL_SUBMISSION_TOKEN` 以 `oj-submission` 身份读取用户、题库和竞赛事实；该凭据不授予浏览器教师权限。执行服务原有 `ExecutionAccessFilter` 已统一限制节点并发和请求字节数，多调用方继续共享该预算。

## 重测交接

现有人工测试点编辑和标程变更入口在元数据事务内保存固定评测版本、赛制和分值及持久交接记录；HTTP 发送发生在提交之后，避免持有题目行锁回调自身。提交端以请求 ID 和内容散列去重，用变更顺序防止旧命令回退评测依据；操作进度、轮次 CAS、旧结果删除和新任务交接在短本地事务中提交。

重测按持久进度分批推进，容量暂满时保留处理中状态，恢复后继续；历史终态总数不会被当作瞬时待判容量。榜单同时核对完整提交版本及交接水位，不能把旧快照与新交接状态拼成最终结果；未同步时现有页面显示同步提示。

本项保留迁出前的终态重测范围。覆盖排队、运行中提交和 AI 晋升等多入口的完整重测协调、发布协调和事件榜单仍分别由后续任务实现，不能把本项称为这些功能已经全部完成。

## 构建与启动

首次迁出后执行干净构建，移除旧 `target` 中已迁出的类和 Mapper XML：

```powershell
mvn clean package
mvn -pl submission-service -am package
```

可执行文件为 `submission-service/target/submission-service-1.0-SNAPSHOT-exec.jar`；不带 `exec` 的普通 JAR 仅供跨模块测试解析类型，不作为核心的运行依赖。运行前将私有配置放在被忽略的 `.env` 或 `application-dev.yml`，不要提交数据库密码和内部令牌。打包排除私有 dev/local/prod/private 配置；IDE 仍可从本地资源加载，JAR 部署使用外部环境或明确的外部配置文件。共享模板见 `.env.example`。

依次启动用户、核心、执行、提交、网关，均通过已有脚本加载私有环境：

```powershell
./scripts/run-service.ps1 -Service user-service
./scripts/run-service.ps1 -Service server
./scripts/run-service.ps1 -Service judge-service
./scripts/run-service.ps1 -Service submission-service
./scripts/run-service.ps1 -Service gateway
```

为每个应用分别运行一条命令。实际端口与注册服务名应对应；直接地址模式需要关闭相应客户端的发现开关，不能以关闭接口接线开关恢复跨表 SQL。

## 显式迁移与回退

应用账号不执行 DDL。使用迁移专用管理员环境配置 `MYSQL_HOST/PORT/DATABASE`、`MIGRATION_DB_USERNAME/PASSWORD`，以及 `USER`、`CORE`、`SUBMISSION` 三组专用账号；三账号必须不同，并限制为所属表 DML。

短暂停止原核心的提交入口和工作者，保存私有数据库备份，再执行增量迁移和逐表授权验证：

```powershell
python scripts/submission_service_database.py backup --env-file <私有迁移环境文件> --output <新的私有备份路径>
python scripts/submission_service_database.py migrate --env-file <私有迁移环境文件>
python scripts/submission_service_database.py grant --env-file <私有迁移环境文件>
python scripts/submission_service_database.py verify --env-file <私有迁移环境文件>
```

上线切换前后核对原有 ID、竞赛归属、源码、评测版本及已完成结果。待判任务沿用原任务、版本和轮次继续，不重新导入业务数据。管理员脚本可重复运行；`--seed-demo` 只适用于全新隔离库。

回退时先停止提交服务和新核心，确认持久交接状态，再执行 `rollback-grants` 及 `verify-rollback`；该模式把提交表权限归还旧核心并禁用提交账号的数据权限。启动迁出前保留的核心 JAR，将网关 `SUBMISSION_ROUTE_URI` 设为 `lb://oj-core`。用户服务与 Redis 会话保持独立。不要同时运行旧核心工作者和新提交工作者作为两个写入所有者。

重新切回时再次执行 `grant`、`verify`，恢复 `SUBMISSION_ROUTE_URI=lb://oj-submission`。新增交接表保留，业务数据不做破坏性逆迁移；回退前后新增用户、提交及结果均需核对。
