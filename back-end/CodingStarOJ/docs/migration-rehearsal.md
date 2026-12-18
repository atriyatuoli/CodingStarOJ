# 保留业务数据的迁移与回退演练

本文配合 `scripts/contest_service_database.py`、`scripts/migration_rehearsal.py` 和[应用运行说明](service-runtime.md)，用于停写维护窗口。先在隔离的脱敏副本上完成演练，再对已核实状态的业务环境安排切换。

## 前提与数据归属

- 保留切换前可执行 JAR、源码提交号、文件 SHA-256、依赖版本和私有环境配置。先核实 MySQL、Redis、Nacos、RabbitMQ、Docker 的实际协议响应；TCP 端口可连接不足以证明服务可用。
- 迁移账号拥有离线 DDL、备份和授权权限；应用使用专用账号。管理密码不进入应用环境、命令参数、日志或 Issue。
- 当前共享数据库有 **39 张表**：用户 1、题库 16、提交评测 12、竞赛 10。Python Agent 不直接访问业务表，通过受认证的 HTTP 协议接收题库任务；Milvus 知识同步仍由独立流程管理。
- 四个业务应用保持 `spring.sql.init.mode=never`，运行 JAR 不携带全库 `schema.sql` / `data.sql`。启动应用不能代替离线迁移；已有数据禁止使用 `--seed-demo`。
- 切换期间只允许一个版本写入同一领域。停止入口和全部业务写入进程，排空已开始的执行与协调操作；确认旧 AI 工作者已退出，防止模型请求重放。处理未完成的竞赛操作、评测变更和重测交接后，迁移工具才允许继续。

私有配置参考 `scripts/migration.env.example`，复制到被忽略的 `.runtime/migration/`，填入目标数据库、管理账号、四个所有者账号和退出正常部署的 `CORE_DB_*` 账号。环境文件采用字面量 `KEY=VALUE`，不执行 shell；已经导出的同名环境变量优先，执行前必须确认其指向同一目标。检查点也包含业务 ID 和摘要，应作为私有运维材料保管。

## 备份、对账与幂等升级

从后端根目录执行，以下路径仅为占位示例，均需替换成当前演练的私有路径。每个输出使用新文件名，工具拒绝覆盖已有备份和检查点。

```powershell
python scripts/contest_service_database.py backup --env-file .runtime/migration/admin.env --output .runtime/migration/before.sql
python scripts/migration_rehearsal.py checkpoint --env-file .runtime/migration/admin.env --scope history --offline --output .runtime/migration/history-before.json
python scripts/contest_service_database.py migrate --env-file .runtime/migration/admin.env
python scripts/migration_rehearsal.py checkpoint --env-file .runtime/migration/admin.env --scope all --offline --output .runtime/migration/schema-first.json
python scripts/contest_service_database.py migrate --env-file .runtime/migration/admin.env
python scripts/migration_rehearsal.py checkpoint --env-file .runtime/migration/admin.env --scope all --offline --output .runtime/migration/schema-second.json
python scripts/migration_rehearsal.py verify --before .runtime/migration/schema-first.json --after .runtime/migration/schema-second.json
python scripts/migration_rehearsal.py checkpoint --env-file .runtime/migration/admin.env --scope history --offline --reference .runtime/migration/history-before.json --output .runtime/migration/history-after.json
python scripts/migration_rehearsal.py verify --before .runtime/migration/history-before.json --after .runtime/migration/history-after.json
python scripts/contest_service_database.py grant --env-file .runtime/migration/admin.env
```

检查点在一个 MySQL 一致性快照中生成各表的主键和行摘要，行内容在数据库内计算 SHA-256，不导出源码、密码、测试输入或模型原文。`history` 覆盖用户、题目、标程、测试点、收藏标签、竞赛报名、已结束提交和用例结果，以及 AI 请求、候选和调用审计；升级后用 `--reference` 按旧列投影，避免新增字段影响核对。旧 AI 的状态、阶段、错误、工作时间和租约允许按照恢复规则变化，这些字段单独核对，不纳入历史请求摘要。待判提交另按下面的评测来源与恢复结果核对。

`all` 覆盖数据库中所有已知业务表。未知表、缺表、主键变化、原列消失、旧行丢失或内容变化均会失败。`--allow-new` 仅允许增加行，不能放过已有行被改写。检查点记录列结构摘要 `schemaHash` 与表数量；`verify` 比较数据和投影，**不将摘要相等当作完整 schema 兼容性检查**。最终应核对 39 表及其列、索引、约束，并检查迁移前后预期的结构差异。

备份必须实际恢复验证。`backup` 使用 `mysqldump --single-transaction --databases`，文件包含原数据库名的 `CREATE DATABASE` / `USE`。只有在**未开放新写入的隔离副本**中，核对全部数据库指令后才能恢复；不能仅更改 mysql 的默认数据库参数便把它当作另一库的备份。恢复后按 `all` 检查点逐项核对。本文工具不自动执行恢复或删除数据库。

`grant` 同时验证四个所有者的逐表 DML、跨领域读写拒绝、DDL/角色/转授权限制，以及旧核心零表权限；`verify` 可单独复核。运行应用须使用这些受限账号，以实际启动结果验证自动建表已关闭。

## 为存量题目启用 C17

本次升级只需对题库执行一次语言回填。新库的示例题已包含 C17。后续教师仍可逐题选择允许的语言，因此只在本次切换窗口内执行回填。

1. 按上述维护流程备份数据库，暂停业务写入，等已受理的评测变更、重测交接完成。记录一份当前题目的 ID 和语言列表，并记录正在进行的比赛的一条历史提交的版本、轮次、分值、结果。
2. 在所有 judge-service 节点准备支持 C17 的执行镜像。更新会读写语言枚举的服务和前端，保持题库服务和入口暂停，直到回填完成。新版题库使用新的 Redis 题目缓存前缀，首次读取会加载回填后的语言列表。
3. 从仓库的 `back-end/CodingStarOJ` 目录进入指向目标库的 MySQL 客户端，使用获准的题库维护账号执行下列命令。先核对当前库及待回填题目数。

```sql
SELECT DATABASE();
SELECT COUNT(*) AS pending FROM oj_problem
WHERE CONCAT(',', REPLACE(supported_languages, ' ', ''), ',') NOT LIKE '%,C17,%';

SOURCE problem-service/src/main/resources/problem-c17-backfill.sql

SELECT COUNT(*) AS pending FROM oj_problem
WHERE CONCAT(',', REPLACE(supported_languages, ' ', ''), ',') NOT LIKE '%,C17,%';
```

4. 确认最后的 `pending` 为零。单条 UPDATE 对每道缺少 C17 的题追加一个语言，包括草稿、归档题和已加入比赛的题；原始语言顺序、标程版本及启用状态均保留。在维护窗口重试时，已包含 C17 的行会跳过。
5. 恢复服务，通过题库及进行中比赛的题目页检查语言选择。在隔离演练库内，用已报名学生在赛中提交 C17，核对新提交绑定的评测版本及比赛计分策略，再核对切换前记录的那条提交。比赛在每次受理时捕获当前题目的评测版本，旧提交继续使用受理时保存的版本和计分依据。

若需中止开放，先暂停新提交、排空已受理的任务。产生含 C17 的提交、标程或固定版本后，保留能读取 C17 的服务处理历史查询和重测。回退陈旧服务前须验证这些数据的读取兼容性；不要用切换前的整库备份覆盖比赛期间的新成绩。

## 为存量题目启用 Python 3

关闭对外入口和后台写入，排空在途工作后停止旧消费者。先升级全部执行节点，核对镜像中的 CPython 版本及真实编译运行结果。保持题库实例（含维护实例）、缓存预热任务和其他 v4 缓存读取者停止，直到 SQL 回填完成。在目标库的 MySQL 客户端，从 back-end/CodingStarOJ 目录执行以下检查和回填。

```sql
SELECT DATABASE();
SOURCE problem-service/src/main/resources/problem-python3-backfill.sql
SELECT COUNT(*) AS pending FROM oj_problem
WHERE CONCAT(',', REPLACE(supported_languages, ' ', ''), ',') NOT LIKE '%,PYTHON3,%';
```

核对 pending 为 0。若本部署已有实例在回填前读过题库，保持读取者停止并清除本部署 Redis 中 `codingstar:cache:v4:` 下已有的题库缓存，避免首次请求读到旧语言列表。升级并启动全部题库、竞赛、提交与后台工作者，确认所有语言枚举和快照消费者均支持 PYTHON3 与新版评测依据，再上线前端并开放入口。回填只追加缺失语言，保留原语言顺序、标程及历史评测数据。用已报名学生刷新进行中的赛题，选 Python 核对双倍限额并提交，再核对历史提交的版本、分值及榜单。回填仅用于此次升级，教师之后仍可逐题调整语言。回退前关闭新提交及重测入口，由兼容工作者处理完待派发、执行中和待重试任务，再停止消费者。仍有待判任务时保留兼容工作者和执行节点。已有 PYTHON3 题目、提交、标程或 v2 固定快照的库须保留能读取这些数据的服务，后续重测仍按绑定版本执行。

## 历史依据与待判恢复

已完成但没有 `evaluation_version` 的历史提交继续通过 API 显示 `evaluationBasis=LEGACY`，不补造当时测试集。已有固定版本继续保留原测试点、资源限制和计分上下文。

旧版 `QUEUED`、`COMPILING`、`RUNNING` 提交没有可靠任务记录时，才进入离线绑定流程。先仅启动题库快照 API 的维护实例，监听本机回环地址，关闭 AI 发布、消费和执行：

```text
AI_DISPATCH_PUBLISHER_ENABLED=false
AI_DISPATCH_CONSUMER_ENABLED=false
AI_DISPATCH_WORKER_ENABLED=false
```

保持其他业务进程、旧工作者和对外入口停止，并使用隔离的发现组或关闭维护实例注册。维护实例使用题库专用账号；迁移环境另填入与它一致的 `INTERNAL_SUBMISSION_TOKEN`。从后端目录执行：

```powershell
python scripts/migration_rehearsal.py bind-pending --env-file .runtime/migration/admin.env --problem-url http://127.0.0.1:8085 --migration-id <本次维护的UUID> --offline
```

该命令调用已有受认证的题库评测协议，未绑定提交获取迁移时快照，已绑定提交读取原版本；随后校验同库保存的快照原文 SHA-256、题目身份与语言、竞赛计分上下文。新绑定必须有标程及测试点，竞赛必须包含隐藏测试点。它在一个事务内创建 `WAITING_DISPATCH` 任务、清除未结束提交的部分执行结果、保存固定版本，并写入 `MIGRATION_BOUND` 审计：

| 来源 | 含义 |
| --- | --- |
| `MIGRATION_CURRENT` | 原提交没有历史快照，明确绑定本次迁移时的版本 |
| `EXISTING_FIXED` | 原提交已有固定版本，仅恢复缺失的持久任务 |

审计保留迁移 UUID、旧状态和版本。它描述恢复依据，不声称迁移快照就是提交当时的历史依据。绑定后 API 的 `FIXED` 表示本轮已有固定依据，来源需结合该审计查询。

重复执行不会重复创建任务；发现已有任务、异常状态、身份不符、评测快照缺失或并发变化时停止，交给人工核查。事务失败会整体回滚；题库 API 可能已经保存的不可变快照无需删除。`--offline` 是操作人员对停写前提的声明，不会替你停止进程或加上全局维护锁。

旧 AI 请求由已有离线迁移导入：未开始的 `QUEUED` 安全派发；没有可靠调用边界的 `GENERATING` 等工作态转为 `UNCERTAIN`，不自动重放。仅在确认全部旧工作者停止后，才可在私有管理环境设置 `AI_WORKERS_STOPPED=true`。已完成候选、审计和教师审核记录保留。后续重试遵循[总期限与教师确认规则](ai-budget-and-retry.md)，不重置原任务预算。

停止维护实例，恢复正常工作开关，再启动执行服务、四个业务服务、Agent 和网关。通过网关核对登录、历史结果与 `LEGACY`、迁移任务真实执行、竞赛报名榜单，以及旧 AI 状态和候选；新建提交和 AI 请求，确认完整链路可用后记录其 ID。

## 接收新写入后的回退

本次支持的实际兼容回退是 **`036f5ac` 的竞赛核心 + 当前用户、题库、提交评测、执行服务和 Agent**。它仅交换竞赛 10 表的写入账号与路由。旧版完整单体和旧 AI 工作者没有通过当前持久任务协议兼容性验证，不属于这个回退方案。

1. 再次停入口、排空任务和协调操作，停止业务写入进程。保存此刻的 `all` 检查点和**包含切换后新增数据**的新备份，记录提交、竞赛、报名、AI 候选及审核结果。切换前旧备份只用于取证，禁止覆盖当前库。
2. 使用当前 `contest_service_database.py rollback-grants` 和 `verify-rollback`，仅将竞赛 10 表交回专用 `CORE_DB_*`，新竞赛账号撤销为 `USAGE`。授权变更前后对 `all` 检查点，业务行必须完全一致。
3. 显式配置 `CONTEST_ROUTE_URI=lb://oj-core`、`CONTEST_SERVICE_ID=oj-core`，保留 `CORE_DB_*`、内部认证和其余领域的专用账号。启动核对 SHA-256 的旧竞赛核心 JAR，并确保其 `spring.sql.init.mode=never`。旧 JAR 的进程生命周期按其既有能力管理，不能假定它实现当前运行端点。
4. 启动其余当前应用，在网关读取回退前新增数据，再创建竞赛、报名和提交，确认结果与榜单可用。不得启动新旧两个竞赛写入者，不得同时启动旧 AI 工作者。
5. 回到新版本前，再停写、保存增量检查点，执行当前脚本 `grant`，恢复 `oj-contest` 配置并启动当前竞赛服务；对账回退期间新增的 ID、完成结果、固定版本与审核记录。已结束竞赛和历史普通提交不自动重测。

若目标旧版本无法理解当前协议或数据格式，保持停写并修复当前版本或另做兼容迁移；不能用“恢复旧备份”代替保留已受理业务的恢复方案。

## 验证记录

一次完整演练应留下以下私有证据：旧版源码和 JAR 校验和、隔离资源归属、恢复前后检查点、重复迁移检查点、最终 schema 差异、五个账号逐表权限验证、待判绑定来源与实际结果、旧 AI 安全恢复状态、新写入 ID、回退前后检查点和再次上线结果。完成后删除所属临时库、账号、队列、注册实例、会话和沙箱，并核对原业务库摘要及原有基础设施容器。

自动化回归入口：`python -m unittest discover -s scripts/tests -p 'test_*.py'`。真实 MySQL 迁移用例仅在显式设置 `CODINGSTAR_MIGRATION_TEST_ENV_FILE`、目标为专用 `codingstar_t26cli_<12位随机十六进制>` 测试库时执行；其中快照 HTTP 边界使用受控响应，不能替代实际服务切换演练。付费模型调用和 Milvus 检索质量需按独立配置验证，不把受控模型响应计作真实模型验收。
