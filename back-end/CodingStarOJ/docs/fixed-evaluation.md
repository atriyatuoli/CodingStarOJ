# 普通提交的固定评测版本（Ticket 07）

普通提交在受理时绑定不可变评测版本、初始轮次 `0` 和 `LIBRARY_FAIL_FAST_V1` 计分上下文，然后进入现有判题队列。排队、核心重启后恢复排队任务、题目归档或教师修改测试点及限制，都不会让该轮次重新读取最新题目配置。

当前仍由 `oj-core` 承载题库和提交领域，内部通过 `ProblemEvaluationDirectory` 协作；同时提供受认证 HTTP 契约，为后续独立部署保留边界。本文记录第 07 项普通提交交付；竞赛准入及竞赛提交固定版本已由[第 08 项](contest-facts.md)补齐，全范围自动重测仍由后续任务交付。消息队列、持久尝试和运行中任务租约恢复也尚未引入；执行端容量不足返回 429 时，仍沿用现有失败处理，可靠重试由后续任务补齐。

## 数据与协议

题库拥有新增的 `oj_problem_evaluation` 表。捕获数据使用现有题目行锁，与测试点、标程及资源限制的变更串行；事务内只访问题库表。数据包含 schema 版本、题目事实、支持语言、时限和内存、按序测试点及样例标记、参考标程 ID/语言/版本，以及 `lines-trailing-whitespace-v1` 比较规则。

版本号是序列化内容 UTF-8 字节的 SHA-256。相同内容复用版本，内容变化产生新版本；持久内容没有修改或删除接口。使用 `LONGTEXT` 保留原始字节并容纳多个大测试点的合并内容，读取时核对摘要、schema 和比较规则，损坏或不支持的数据明确失败，不退回最新题目数据。容量仍受 MySQL 包大小及应用内存约束。

提交领域在 `oj_submission.evaluation_version` 保存引用，在 `evaluation_scoring_policy` 保存适用计分规则，沿用 `rejudge_round` 作为轮次。绑定与提交在同一条 INSERT 保存，工作者只按该引用读取普通提交的测试集和限制。比较仍复用原 `OutputComparator`：统一换行、去除行尾空白及末尾空行，保留行内差异；遇到首个失败测试点结束普通评测。

内部接口由既有 `InternalApiFilter` 验证调用方和令牌，当前调用方为 `oj-core`：

| 方法 | 路径 | 内容 |
| --- | --- | --- |
| GET | `/internal/v1/problems/{problemKey}/facts` | 题目就绪、归档、发布与语言事实；不返回测试数据或标程源码 |
| POST | `/internal/v1/problems/{problemKey}/evaluations` | 捕获并返回不可变评测数据；相同内容幂等复用 |
| GET | `/internal/v1/problems/evaluations/{evaluationVersion}` | 读取指定版本，未知版本返回 `404 / EVALUATION_NOT_FOUND` |

这些接口只读取题库所属事实，不复用公开详情或提交统计，不据此授予学生可见性或竞赛权限。网关继续禁止公开访问内部路径。隐藏测试输入和答案只存在受控评测数据中，公开提交查询仍按原规则遮蔽隐藏输出。

公开 `GET /api/submissions/{id}` 增加 `evaluationVersion`、`evaluationRound`、`evaluationBasis` 和 `scoringPolicy`；不附带隐藏测试集。前端详情显示版本与轮次，页面轮次从 1 开始显示。版本完整值可从标题提示和接口读取。

## 显式迁移与启动

从 `back-end/CodingStarOJ/` 执行，使用现有私有迁移配置：

```powershell
python scripts/user_service_database.py migrate --env-file .env.migration
python scripts/user_service_database.py grant --env-file .env.migration
python scripts/user_service_database.py verify --env-file .env.migration
mvn clean package
```

迁移新增一张题库表和提交表两个可空列，支持重复执行；不播种演示数据，不回填历史版本，不改变旧完成结果或既有轮次。授权命令按当前 schema 将新增表加入核心专用账号的逐表 DML，用户账号仍只访问 `oj_user`，应用继续禁用自动 DDL/初始化。

没有保存历史依据的记录返回 `evaluationBasis=LEGACY`、`evaluationVersion=null`，计分上下文未记录时为 null。第 08 项之前的竞赛历史也明确标记未保存固定依据，新受理的竞赛提交则绑定固定版本。旧完成结果继续查询；缺少依据的旧排队普通提交恢复时明确失败并提示重新提交，避免用新测试集冒充当时依据。带版本的排队任务则沿用原版本恢复。现阶段运行中的任务仍按既有重启处理规则失败，持久领取和租约恢复由后续任务补齐。

继续使用[独立用户服务运行说明](user-service.md)中的四个启动命令，无需新增运行凭据。新增表和私有备份仍只由迁移账号管理 DDL。

## 验证与回退

验收通过原网关提交与查询入口：用一个受限长任务占住判题工作者，学生普通提交 A 排队；教师修改样例及资源限制，旧标程按原规则停用，学生新提交须等待标程重新验证。教师通过原有普通调试入口提交相同代码 B；停止核心后，等待有时限的占位任务结束并释放执行端容量，再重启核心恢复队列，A 按旧版本通过，B 按新版本得到错误答案。重新验证标程后，学生可以按新版本提交，旧结果保持不变。核对版本、轮次、旧测试集及资源限制，并确认隐藏输出仍被遮蔽。复用真实 Docker 的 C++17/Java21、标程、测试点管理、受控 Agent 候选审核及竞赛榜单流程，AI 桩验证不等同于真实模型或 Milvus 联调。

回退前停止新受理，等待所有已受理任务完成，核对 `QUEUED/COMPILING/RUNNING` 数量均为 0，再使用保留的上一版核心 JAR；用户服务、网关和运行账号沿用本阶段配置。旧工作者不理解版本绑定，队列未排空时应保持当前版本处理待办，暂不切回旧包。保留新增表和列，使用同一最新数据库，不恢复旧备份覆盖新增提交。旧包期间产生的未记录版本结果在再次切回新版时显示为 LEGACY。

迁移前后按原有列核对用户、题目、竞赛、提交及测试点结果摘要；新增列为空的历史记录应保持原始结果和时间。私有凭据、原库摘要、备份、执行日志和开发工作流产物均保持 Git 忽略。
