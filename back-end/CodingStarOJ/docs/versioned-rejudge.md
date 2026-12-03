# 版本变更与重测协调

测试点新增、编辑、删除，验证通过的标程激活，以及教师审核后的 AI 候选提升，均通过持久变更操作生效。接口返回的 `operation` 分别说明 `effective`、`rejudgeComplete` 与 `progressAvailable`；HTTP 202 只表示受理。未关联未结束竞赛时，修改在本地事务中直接生效。

## 范围和固定依据

教师保存标程、新增或编辑测试点时，题库服务将校验交给 Java 21 虚拟线程，释放当前 Servlet 请求线程。HTTP 连接等待校验和本地写入完成，再返回校验结果和生效进度。三类请求在每个题库实例共用 `judge.max-concurrent-jobs` 个校验名额，满载返回 HTTP 503，客户端可沿用原操作 ID 重试。校验在进程内执行，进程退出后需要客户端重试；已持久受理的版本变更按既有协议恢复。

题库在父题目锁内保存不可变评测版本、完整应用计划和操作，并按题库拥有的使用预留事实固定竞赛范围：全部草稿，以及当时尚未结束的已发布竞赛。之后竞赛因时间流逝结束，不会从已受理的范围中消失。普通历史、此前已结束或已取消竞赛不自动重测。教师试做参与重测，继续排除在榜单之外。

每个范围从竞赛所有者取得计分依据，经提交所有者确认后才能切换有效测试集和标程。父题目锁和使用预留互斥，阻止发布、引用变更与待生效评测变更交叉；题面文字、难度与标签仍可修改。样例、语言、时限、内存、归档与发布状态保留原占用保护。

提交所有者用短事务按批为排队、运行中和已完成提交提升轮次，绑定固定评测版本并保存 `WAITING_REJUDGE` 及成员记录。旧任务失效，旧结果不能覆盖新轮次。全部范围受理后，题库在一个事务中切换用例、活动标程及 AI 入库标记，并验证最终摘要等于待生效版本，再逐个确认任务交接。没有跨服务数据库事务或持锁 HTTP。

`commit` 后，提交服务按派发容量自行激活等待任务，不再依赖题库继续在线。历史重测数量可以超过同时派发容量；新增提交仍受容量限制。新提交受理与变更准备共享提交所有者的准入锁，用捕获时的变更序号消除捕获旧版本到落库之间的竞态，同时保留本次竞赛准入确定的分值。普通判题结果不自动重试；基础设施故障继续沿用判题恢复机制。

## 请求和进度

测试点新增/编辑、标程保存及 AI 候选提升的请求体可携带小写 UUID `operationId`；删除测试点通过 `Idempotency-Key` 携带。前端为同一内容保留请求标识，网络失败后显式重试沿用该标识。相同教师和内容返回原操作及原保留编号/版本，更改内容或教师后复用标识返回 409。

教师可以查询 `GET /api/admin/problems/{problemKey}/evaluation-changes/{operationId}`，或以 `latest` 查询最近一次操作。`POST .../{operationId}/resume` 可触发一次有界恢复。进度只包含操作及计数，不返回隐藏输入、答案或标程。管理面板自动轮询；依赖故障和进度查询失败会显示未确认状态。

内部接口均要求既有服务令牌及允许的调用者，浏览器身份不能替代服务认证：

| 接口 | 行为 |
| --- | --- |
| `/internal/v1/submissions/evaluation-changes/prepare` | 校验不可变版本，分批保存新轮次，重复调用继续原进度 |
| `/internal/v1/submissions/evaluation-changes/commit` | 持久交接并在容量内派发，回执丢失可重放 |
| `/internal/v1/submissions/evaluation-changes/status` | 查询总数、完成、被后续轮次替代及待完成数量 |

这些 POST 接口使用同一份 `EvaluationChangeCommand`。每个竞赛/题目的递增变更序号阻止过期确认、并发未确认操作及相同序号的不同请求覆盖当前依据。先前操作的进度仍可查询，后续轮次取代的成员计入 `superseded`。

竞赛通过受认证的 `GET /internal/v1/problem-uses/{contestId}/evaluation-barrier` 读取题库拥有的变更序号和待确认操作数，在读取提交快照前后各检查一次。已受理但尚未到达提交服务的变更也使榜单显示同步中；两次序号不同也不能确认最终结果。交接确认后，继续由提交快照核对有效待判，教师试做不进入榜单待判计数。题库依赖不可用返回失败，不将未知状态报告为最终成绩。

## 升级和恢复

先停止写入并保存私有数据库备份，排空旧重测 outbox，完成尚未确认的竞赛操作和使用预留。按 [提交服务说明](submission-service.md) 运行既有 `submission_service_database.py backup`、`migrate`、`grant`、`verify`，然后同步升级核心、提交服务、共享契约客户端与前端。

迁移增加 `oj_problem.evaluation_change_sequence`，以及以下四张表，保留已有业务数据：

| 所有者 | 表 |
| --- | --- |
| 题库 | `oj_problem_evaluation_change`、`oj_problem_evaluation_scope` |
| 提交评测 | `oj_submission_evaluation_change`、`oj_submission_evaluation_member` |

运行账号仍只有所属表的 DML 权限，不获得 DDL 权限。合并 schema 共 32 张表，其中提交所有者有 10 张表。迁移拒绝尚未完成的旧重测交接和新协调准备；回退运行权限还拒绝待确认变更、已准备但未确认的新轮次，以及 `WAITING_REJUDGE` 积压。不要在这些操作未完成时切换回旧写入者。

题库恢复器默认每秒运行，以操作 owner、60 秒租约和 fencing token 保护每次短事务更新；进程重启后接管已到期操作并重放原回执。设置 `problem.evaluation-change.relay-enabled=false` 可暂停自动协调，`problem.evaluation-change.poll-ms` 调整轮询间隔。提交激活恢复器随 `judge.dispatch.worker-enabled` 启停，使用既有派发轮询与批量大小。缓存失效也留有持久待处理标记，临时故障后继续刷新。

题库现由独立 [problem-service](problem-service.md) 承载，竞赛仍在 `server`。本文的三账号升级步骤对应题库迁出前基线；当前部署使用题库说明中的四账号管理入口。Python Agent 的生成、知识检索和标程验证边界保持原样，新增协调从教师确认提升候选这一环节开始。
