# 竞赛事实边界与提交快照（Ticket 08）

竞赛仍在 `oj-core` 中运行。本阶段将竞赛准入、题库隐藏、赛题字段保护及受影响竞赛范围收敛到 `ContestFactsDirectory`，并已接入真实提交、题库读取和管理操作。事实提供者只读取 `oj_contest`、`oj_contest_problem`、`oj_contest_registration`，不复用公开竞赛详情，不回调题库、提交或榜单，避免后续拆分形成循环调用。

## 受控协议

所有路径都由既有 `InternalApiFilter` 验证调用方与令牌，网关拒绝公开访问。浏览器 Cookie 或伪造身份头不能代替内部凭据。

| 方法 | 路径 | 结果 |
| --- | --- | --- |
| POST | `/internal/v1/contests/{contestId}/admission` | 准入及本次计分、试做快照 |
| POST | `/internal/v1/contests/problems/visibility` | 请求范围内被隐藏的题目 ID；每批最多 500 个 |
| GET | `/internal/v1/contests/problems/{problemId}/protection` | 当前保护该题元数据的竞赛 ID |
| GET | `/internal/v1/contests/problems/{problemId}/affected` | 该题受变更影响的未结束竞赛 ID |
| GET | `/internal/v1/contests/{contestId}/problems/{problemId}/scoring` | 当前赛制与题目分值；用于旧任务及现有重测适配 |

准入请求包含 `problemId`、`userId`、`teacher`、`receivedAt`。这些是提交领域从可信身份及注入的 `Clock` 取得的内部事实，公开创建提交 DTO 不接受这些授权字段。提交服务在开始处理时生成一次接收时间，准入与 `created_at` 使用同一个值；内部请求的 `receivedAt` 不代表浏览器可以指定过去时间。

准入依次验证竞赛为 `PUBLISHED`、学生时间处于 `[start_at,end_at)`、题目属于竞赛、学生已经报名。对应错误保持 `404 CONTEST_NOT_FOUND`、`409 CONTEST_NOT_STARTED/CONTEST_ENDED`、`404 PROBLEM_NOT_FOUND`、`403 NOT_REGISTERED`。教师试做不受窗口和报名限制，但仍要求已发布竞赛和赛题归属；试做身份落库后不随角色变化，也不进入榜单。报名仍由原竞赛报名入口处理，幂等语义不变。

提交入口在调用准入前继续检查题目存在且未归档，因此归档题目仍优先返回 404，不会先暴露竞赛已结束或未报名信息。原竞赛题目页面先校验竞赛题集可见性与赛题归属，再读取详情及当前用户个人状态；个人状态不再重复套用公开题库隐藏规则。未报名、赛前及非本竞赛的题目仍不可见，公开题库和个人状态入口继续按隐藏规则返回 404。

题库可见性保持隐藏优先并集：任一未结束的已发布引用会隐藏题目；已结束或取消但未显式释放的引用也会隐藏。草稿引用不隐藏题目，但参与字段保护与受影响范围。字段保护继续限制样例、时限、内存、支持语言、归档及发布状态，测试点和标程仍可按现有流程维护。

本次补齐原归档、恢复入口遗漏的字段保护检查：存在未结束竞赛引用时，实际改变归档状态返回 409；事实依赖读取失败时拒绝变更。重复归档已归档题、恢复未归档题仍保持原有幂等行为。

## 固定评测与计分

新竞赛提交与普通提交一样绑定题库拥有的不可变评测版本和初始轮次。竞赛另保存 `CONTEST_ICPC_V1` 或 `CONTEST_IOI_HIDDEN_V1`，以及 `evaluation_problem_score` 分值快照；教师试做沿用 `test_submission`。这些字段与提交记录一起 INSERT 后才进入现有工作者。

工作者按版本读取固定测试集与资源限制，按保存的规则计分，不重新读取当前竞赛赛制与分值。ICPC 继续遇错停止；IOI 只运行并统计隐藏测试点，按固定分值计算部分分。公开提交查询只增加既有安全版本信息，不包含隐藏输入、答案或标程源码。

已完成的旧记录保持原结果，未记录版本的竞赛历史仍显示 `LEGACY`。旧竞赛待判任务暂沿用原评测路径，通过受控事实接口取得当前计分配置，不伪造历史快照；依赖不可用时失败，不能默认 ICPC 或默认放行。缺少版本的旧普通待判任务仍按第 07 项明确失败。

现有终态重测会同时更新版本、规则、分值和轮次，避免新增固定版本使改测试点后的重测继续使用旧数据。它仍只重置终态提交；排队、运行中提交的统一重测、持久协调与恢复由 Ticket 17 交付。RabbitMQ 和持久任务恢复也尚未在本阶段引入。

## 本地调用与 HTTP 验证

默认 `CONTEST_SERVICE_HTTP_ENABLED=false`，领域仍共处核心时使用本地只读提供者。设置为 `true` 后，消费者统一使用受认证 HTTP，提供者控制器始终直接调用本地实现，不会递归选择远端适配器。

- 启用 Nacos 时，按 `CONTEST_SERVICE_ID` 查找实例，当前默认 `oj-core`；找不到实例返回依赖错误，不回退固定地址。
- 未启用 Nacos 时，使用 `CONTEST_SERVICE_BASE_URL`，默认 `http://127.0.0.1:8082`；核心自定义端口时需要相应调整。
- 内部令牌沿用私有环境中的 `INTERNAL_CORE_TOKEN`。`CONTEST_SERVICE_TIMEOUT_MS` 默认 3000 毫秒，限制连接与响应读取，包括收到响应头后停滞的响应体。

HTTP 适配器不缓存权限、不重试请求、不跟随重定向、不转发浏览器 Cookie。超时、断连、无实例、鉴权失败、非 JSON、超量或不完整响应统一返回 `503 CONTEST_FACTS_UNAVAILABLE`；已知业务拒绝保留原错误。读取失败不能解释为空集合、无保护或默认公开。

## 迁移、验证与回退

先停止旧核心受理并保留备份，再从后端根目录使用已有私有迁移配置执行：

```powershell
python scripts/user_service_database.py migrate --env-file .env.migration
python scripts/user_service_database.py verify --env-file .env.migration
mvn package
```

仅新增可空列 `oj_submission.evaluation_problem_score INT NULL`，支持重复迁移，不回填历史版本或分值，不更改既有用户、提交和结果。应用继续禁止启动时 DDL，运行账号仍采用原逐表 DML 权限。

回归从公开提交及内部 HTTP 入口验证窗口端点、伪造时间、教师试做、错误优先级、隐藏并集、字段保护、依赖故障及恢复；判题协议验证固定 IOI 分值和样例排除。真实环境在临时库启动用户服务、核心、执行服务和网关，使用真实 Redis、Nacos 与 Docker 判题；通过故障代理中断竞赛事实 HTTP，检查拒绝期间没有新增提交或解除保护，并验证现有 AI 候选审核流程。模型使用受控 HTTP 桩，这不代表真实模型或 Milvus 联调完成。

回退时先停止受理并排空评测队列，再使用基线 `ec17683` 构建的上一版核心。保留新增列和最新数据库，避免覆盖切换后新增记录；旧包创建的未记录竞赛版本仍标为 LEGACY。工作流记录、备份、日志、私有配置和令牌不进入版本管理。
