# 题库与竞赛的领域访问边界

题库、竞赛和 AI 审核目前仍运行在 `oj-core`。本阶段移除跨领域 Mapper 和榜单的题库联表查询，保持原 `/api` 路径、共享会话及教师审核流程。后续竞赛协调新增的表与迁移步骤见[竞赛发布与引用协调](contest-coordination.md)。

## 接口归属

| 使用方 | 边界 | 内容与约束 |
| --- | --- | --- |
| 竞赛编辑、发布 | `ProblemCatalogDirectory` | 题目标识、发布/归档状态、支持语言、有效标程及隐藏测试点是否存在；不返回标程和测试集 |
| 竞赛题集、管理页和榜单 | `ProblemCatalogDirectory.names` | 每批最多 200 个题目 ID，返回 key 和标题；榜单只在允许展示完整矩阵时读取名称 |
| 已获准的竞赛内题目页 | `ProblemCatalogDirectory.contestPage` | 题面、公开样例、标签及当前浏览者个人状态；先由竞赛验证窗口、报名和题目归属，题库继续验证学生可用状态 |
| 题库列表、详情、收藏与受保护修改 | `ContestFactsDirectory` | 隐藏并集、保护结论和受影响竞赛，不读取竞赛表，不回调竞赛公共详情 |
| 评测版本变更 | `ContestRejudgeDirectory` | 题库先捕获固定版本，再把版本引用交给竞赛保存重测交接；竞赛提供方不再回调题库捕获版本 |
| AI 历史错误样本 | `SubmissionFactsDirectory.wrongSamples` | 沿用受限数量、源码字节和调用方授权；AI 不读提交表，也不将源码或隐藏答案加入公共知识库 |

`LocalProblemEvaluationDirectory` 只读取题库所属表。`LocalProblemCatalogDirectory` 不调用公共详情控制器；其题面基础读取不包含竞赛可见性回调。个人状态在该受控页面组合边界通过已有提交事实接口补充，缓存对象先复制再附加当前用户数据。`ContestDetailPolicy` 仅负责竞赛自己的详情准入规则，不再与题库可见性适配器混用。

题库的 `ProblemService`、`ProblemMetadataService`、`ProblemSolutionService`、`ProblemTestCaseService` 和 `ReferenceSolutionService` 继续作为所属管理操作的应用接口。AI 整题物化仍在题库内执行：标程与 validator 沙箱验证、独立程序差分、候选版本检查、`REVIEW_REQUIRED` 草案预览和独立教师发布命令均保留。此次不新增绕过这些门禁的通用写表或内部发布接口。

## 内部 HTTP 与权限

内部接口经过 `InternalApiFilter` 认证，网关不对浏览器开放 `/internal`：

- `GET /internal/v1/problems/{key}/readiness`、`GET /internal/v1/problems/ids/{id}/readiness` 返回就绪标记。
- `POST /internal/v1/problem-catalog/summaries` 接收 `{"problemIds":[1,2]}`。
- `POST /internal/v1/problem-catalog/{key}/page` 接收可信竞赛服务从已认证用户产生的 `userId`、`teacher`。这不是浏览器可自行选择身份的 API。

目录名称和页面只允许 `oj-core`、`oj-contest`。`oj-submission` 不能用它们取得其他用户个人状态。新增竞赛调用方不能读取或捕获含隐藏测试集的评测版本；该权限只属于既有核心、提交评测及题库调用方。页面响应不包含参考程序、validator 或隐藏输入输出。

HTTP 客户端共用有界传输：一次选择一个实例，不跟随重定向、不自动重试，约束完整响应期限和字节数，检查状态包装、必要字段及请求范围。超时、错误凭据、错误范围或缺失权限依赖返回明确的 `503`，不把失败转换为空权限结果、默认公开或本地 SQL 回退。有效资源不存在仍返回 `404`。

## 开关与后续阶段

默认 `CORE_PROBLEM_CATALOG_HTTP_ENABLED=false`、`CORE_CONTEST_FACTS_HTTP_ENABLED=false`，核心的两个领域使用本地接口实现。这些是核心专用开关，避免共享环境变量关闭提交服务必需的评测和竞赛客户端。题目目录使用 `problem-service.catalog-http-enabled`，受控评测客户端继续使用独立的 `problem-service.http-enabled`。内部控制器始终注入显式的本地实现，避免把 HTTP 客户端再次作为提供方而递归。

```dotenv
CORE_PROBLEM_CATALOG_HTTP_ENABLED=false
PROBLEM_SERVICE_BASE_URL=http://127.0.0.1:8082
PROBLEM_SERVICE_TIMEOUT_MS=15000
CORE_CONTEST_FACTS_HTTP_ENABLED=false
CONTEST_SERVICE_BASE_URL=http://127.0.0.1:8082
CONTEST_SERVICE_TIMEOUT_MS=3000
```

发现模式沿用 Nacos 开关及独立服务 ID，尚未迁出时 ID 为 `oj-core`。真实令牌保存在私有环境文件。

竞赛发布已由[持久操作与题目使用预留](contest-coordination.md) 接管。就绪查询只用于目录读取与展示，不能代替使用预留；跨进程配置需同时启用 `CORE_PROBLEM_USE_HTTP_ENABLED=true`。受保护修改改为查询题库自己的使用事实，不在题目锁内等待远程竞赛查询。

第 17 项覆盖评测变更的完整协调、排队和运行中提交的重测；当前保留第 14 项终态重测交接范围。第 18 项迁出题库进程并收紧真实账号；此次没有宣称题库和竞赛已独立部署或已隔离数据库账号。

## 验证入口

定向执行 `ProblemEvaluationHttpTests`、`RemoteProblemCatalogDirectoryTests`、`ContestProblemPageHttpTests`、`ContestProblemProtectionHttpTests` 和既有竞赛/AI 回归。通过网关验证题目详情、标签收藏、标程和测试点管理、竞赛题集、榜单及 AI 草案审核；受控故障应证明权限失败关闭且无循环调用。

## 题库自测

登录用户通过 `POST /api/problems/{problemKey}/self-runs` 发送 `language`、`sourceCode`、`stdin`、`requestKey`，从 `data.runId` 取得短期任务标识。`requestKey` 为 1 至 128 个英文字母、数字、下划线、连字符或点。源码使用判题配置的 UTF-8 字节上限，标准输入允许为空，最多 64 KiB。同一用户在同题重放相同请求会得到原任务，改变载荷返回 409，已有活跃自测时发起另一请求返回 429。

通过 `GET /api/problems/{problemKey}/self-runs/{runId}` 查询本人的任务。两个端点均校验当前题库可见性并拒绝归档题。执行仅使用请求中的标准输入及题目时间、内存限制。自测不产生正式提交、评分或榜单记录。

结果包含 `runId`、`status`、`stdout`、`stderr`、`diagnostics`、`timeMs`、`memoryKb`。排队和执行中分别为 `QUEUED`、`RUNNING`。终态为 `SUCCEEDED`、`COMPILE_ERROR`、`RUNTIME_ERROR`、`TIME_LIMIT`、`MEMORY_LIMIT`、`OUTPUT_LIMIT`、`BUSY` 或 `SYSTEM_ERROR`。输出和诊断各自最多展示 16 KiB，超过上限的字段附有截断提示，未取得的资源用量为 null。任务和结果的恢复与保留时长由 Redis 租约和过期设置控制。
