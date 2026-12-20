# 独立题库服务

`problem-service` 独立构建并注册为 `oj-problem`，默认端口 8085。它拥有题目、标签、收藏、测试点、标程、不可变评测版本、竞赛使用预留和评测变更协调，以及 AI 输入生成和整题生成的任务、候选、调用审计与教师审核。竞赛、报名及榜单由 `contest-service`（`oj-contest`）承载，旧核心已退役。

## 请求与数据边界

教师可维护全站共用的知识点目录。以下接口要求教师会话，写操作同时校验 CSRF。

| 方法与路径 | 行为 |
| --- | --- |
| GET `/api/problem-tags/manage` | 按 page（默认 1）、pageSize（默认 20，上限 100）、keyword（名称或代码的字面子串）、category 和 active 查询。返回 items、page、pageSize、total、categoryCounts，越界页回退到末页。 |
| GET `/api/problem-tags/manage/categories` | 返回自定义大类名称，含空大类。 |
| POST `/api/problem-tags/manage/categories` | 提交 displayName 创建大类。名称去除首尾空白后长 1 至 32，不能以 @ 开头，重名返回 409。 |
| POST `/api/problem-tags/manage` | 提交 displayName、category 和可选的 code，默认启用。code 缺失、为 null 或空白时自动生成 `TAG_` 加 10 位大写十六进制字符。成功时 data 返回实际编号字符串。手填编号重复返回 409，自动编号冲突时最多尝试 3 次。 |
| PUT `/api/problem-tags/manage/{code}` | 同样提交三个字段，只允许修改名称和分类。 |
| PUT `/api/problem-tags/manage/{code}/active?active=false` | 传 true 启用，false 停用。存在题目关联或 AI 出题任务快照引用时，停用返回 409。 |

管理列表按分类、启用状态、名称、代码升序排列。每项含 code、displayName、category、active、problemCount，仅对当前页统计关联题数，包含草稿和归档题。categoryCounts 按关键词和状态统计各大类数量，total 同时应用分类筛选。管理列表由数组改为分页对象，前后端须配套更新。

手填编号去除首尾空白并转为大写，须匹配 `[A-Z0-9_-]{2,64}`。编辑时编号必填且不可更改。名称去除首尾空白后长 1 至 64，分类取 ALGORITHM、DATA_STRUCTURE、TECHNIQUE、SYNTAX 或已创建的自定义大类名称。除新增知识点外，写入成功返回空数据，参数错误返回 400，目标不存在返回 404。题目和生成任务写入引用时锁定目录行，与停用互斥。历史任务的题目方向保持不变。

沿用 oj_knowledge_tag 目录。自定义大类使用保留代码 `@CATEGORY:名称`，category 固定为 `@ROOT`，active 固定为 false。大类行不参与知识点分页、启停、公开选择或题目关联。无需修改旧数据或表权限。回退至仅支持内置分类的版本前，应先将自定义大类下的知识点移至内置分类，避免旧版选择器遗漏这些知识点。

前端地址不变。网关将 `/api/problems`、`/api/problem-tags`、`/api/admin/problems`、`/api/test-case-generations`、`/api/admin/problem-generations` 及其子路径转给 `oj-problem`。没有可用实例时返回 503，不转回核心。题库与用户、提交评测及竞赛使用认证 HTTP 协作；题库没有其他所有者的 Mapper，核心也不再包含题库运行代码或 Mapper。

核心通过题库目录和使用预留接口取得就绪、赛题页面、确认回执与榜单屏障；提交服务通过题库接口捕获、读取固定评测版本。题库校验竞赛可见性时，读取自己的保守预留并查询竞赛事实；必要依赖失败时不将题目视为公开。没有跨表 SQL 回退。已有 [版本变更协调](versioned-rejudge.md) 和 [竞赛协调](contest-coordination.md) 继续工作，旧的终态重测 Outbox 仍由核心负责排空。

仍共用 MySQL 数据库，四个运行账号只访问所属表：用户 1、题库 16、提交评测 12、竞赛 10，共 39 张表。旧核心账号只有 USAGE。当前 AI 恢复与升级步骤见 [AI 任务持久派发](durable-ai-tasks.md)。

## 题库自测的运行与恢复

题目页自测使用当前代码和一份标准输入。结果与请求回执仅在 Redis 中短期保存。编译和运行沿用 judge-service 的题目限制，发布时先升级 judge-service 的自测容量控制，再升级题库和前端。默认两个执行槽位中，自测最多占用一个；单槽节点对自测返回繁忙。

教师题目管理列表 `GET /api/admin/problems` 对已发布、标程就绪且未归档的题目实时填充 `hiddenByContest`。该字段使用与公开题库相同的竞赛隐藏规则，查询结果随赛题公开状态变化。竞赛可见性查询不可用时返回 `null`，仍可加载管理列表。草稿、归档或缺少有效标程的题目也返回 `null`。

每个用户同时最多运行一次，其他用户和题目不能读取该结果。相同用户、题号和请求键在保留期内可重放相同内容，内容变化返回冲突。服务进程中断后，运行在租约到期时显示中断，用户可以重新运行。默认租约为 8 分钟，结果和回执自受理起保留 20 分钟。调整 `self-run.lease-duration` 时应覆盖编译和单次运行的完整远程调用预算，`self-run.retention` 必须长于租约。

## AI 行为与本阶段范围

Java 题库通过 `X-Agent-Token` 调用 Python 的 `/v1/input-spec/extract`、`/v1/test-cases/generate`、`/v1/problems/generate` 和 `/v1/problems/repair`。Python 的模型及 Milvus 客户端保持独立，Java 不启动 Python 子进程，也不向 Python 授予业务表或浏览器会话权限。

保留现有字段白名单、响应体积、工作流审计、输入结构和候选版本检查。AI 测试输入经权威标程执行形成答案，教师确认后才能提升为测试点；整题候选通过 validator、标程及独立程序的执行验证后进入审核。发布是独立命令，只能确认当前已验证版本；过期版本、非法候选包与标程不一致均不能发布。生成不直接公开题目。

两类 AI 任务已采用统一 Outbox、可靠消息交接、原子领取和独立续租；只有未调用模型或明确未受理的任务允许有界恢复，结果不确定时停止自动生成。Python 经 Nacos 注册并由 Java LoadBalancer 发现，详见 [Agent 发现](../../../agent/README.md) 与 [持久任务](durable-ai-tasks.md)。更细的总预算与教师手动重试仍属后续范围。

## 构建与 Windows 启动

迁出后首次执行干净构建，清除旧 `target` 中的题库类及 XML；后续可只构建题库及其共享库：

```powershell
mvn clean package
mvn -pl problem-service -am package
./scripts/run-service.ps1 -Service problem-service
```

可执行文件为 `problem-service/target/problem-service-1.0-SNAPSHOT-exec.jar`，普通 JAR 不是独立应用。启动脚本读取被忽略的后端 `.env`，使用 `PROBLEM_DB_*` 和 `INTERNAL_PROBLEM_TOKEN`。用户、核心、提交服务也必须配置同一个题库调用方令牌，以认证 `oj-problem`；不要把它复用为网关、Agent 或执行令牌。所有业务应用使用相同 Redis 会话参数，各自重新校验用户身份。

正常演示启动用户、竞赛、执行、题库、提交服务及网关。Nacos 开启时，各 Java 客户端按服务名发现；关闭发现调试时，显式设置相应 `*_SERVICE_BASE_URL`。应用的 `/actuator/health/liveness` 与 `/actuator/health/readiness` 不请求模型；教师 AI 健康入口会执行已有的受控能力检查。

## 题库迁出阶段的历史回退参考

以下记录旧核心仍在运行时的题库迁出步骤。当前部署使用四个独立业务服务，升级 AI 协议应采用 [AI 任务说明](durable-ai-tasks.md) 的四服务管理入口，不得让旧 AI worker 重放不确定请求。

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
