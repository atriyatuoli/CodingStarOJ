# AI 总期限、共享配额与人工重试

## 指定知识点

教师调用 `POST /api/admin/problem-generations` 时可传 `tagCodes`，例如 `{"tagCodes":["TECHNIQUE_PREFIX_SUM"]}`。已选知识点时可省略 `topicHint`。题库按目录校验有效代码，去重后最多 32 项，按代码排序。知识点名称和教师填写的方向组成发给 Agent 的 `topicHint`，总长度上限 1000。任务指纹包含选中的代码，未选时沿用原算法。

部署前执行 `database/schema.sql` 中的幂等迁移，为 `oj_ai_problem_generation` 增加可空列 `tag_codes`。旧任务的 NULL 表示未选。重试时重新检查代码有效性并保留原题目方向。创建草稿时按任务代码写入知识点。回退旧版本前应先处理完带标签的任务，旧版本会忽略该列。

## 目标语言

教师请求的 `targetLanguages` 是允许提交的语言，省略或传空数组默认全部开放。题库按 CPP17、JAVA21、C17、PYTHON3 的优先级从中选第一种，仅将该语言作为 Agent 的 `targetLanguages`，生成一份 PRIMARY 和一份 INDEPENDENT。前者生成答案，后者核对。落库时从任务快照恢复全部提交语言。详情的 `referenceLanguages` 用于显示实际标程语言。已有多语言初审包继续按原协议处理。输入校验器与测试数据生成器固定使用 CPP17。

## 正式数据生成前的教师初审

题库创建整题任务时向已认证的 sandbox-v1 生成接口发送 `_phase=draft`。模型只生成样例输入，Agent 从第一组推导 sampleInput，初审草稿不含 sampleOutput 和各组 outputData。返回空 testCases 和 draftOnly 标记。禁止派发 test_plan 或创建测试生成器。

CHECK_PUBLIC_SAMPLES 用 Docker 运行主标程生成全部公开输出。RECHECK_PUBLIC_SAMPLES 用独立解逐组复算。两者均须正常退出、满足资源限制且使用可信计量，按平台标准输出比较器核对。仅全部一致时写入各组 outputData、首组 sampleOutput 及私有候选摘要，进入 DRAFT_REVIEW。审核前不使用模型预测值。分歧、编译失败、执行异常或无效输出分别记录 DRAFT_SAMPLE_CONFLICT、DRAFT_SAMPLE_COMPILE、DRAFT_SAMPLE_EXECUTION、DRAFT_SAMPLE_OUTPUT。允许教师确认费用后从头重试。已审核的样例在后续模型修复中保持不变，仍需沙箱再验证。

仅所属教师可通过任务详情读取初审题面、样例、题解和主标程。独立审核页调用 GET /api/admin/problem-generations/{id}/review，仅所属教师可读取题面、主标程、解题思路与证明。响应禁止缓存。初审通过时在同一事务保存私有 DRAFT_PREVIEW_V1 快照，后续处理中或失败后返回只读版本（approvedDraft=true）。历史任务缺少快照时，若已启动正式数据生成可查看留存候选。终审及发布后展示对应题包。终审页通过已有教师测试点接口查看正式数据，文件型测试点按组请求。审核预览的 timeLimitMs 与 memoryLimitMb 展示题目基础限制。终审时 casePurposes 按实际 caseIndex 提供测试计划中的 category 和 rationale，排除公开样例。数量或版本不匹配时不关联目的。测试目的描述设计意图，不作为实际覆盖证明。阶段事件不含源码。教师明确同意后向 `POST /api/admin/problem-generations/{id}/approve-draft` 提交 `{"version":"当前摘要","confirm":true}`。状态或摘要变化、重复确认均拒绝。同一事务内绑定版本并重新派发原任务，保留调用计数和事件游标，为确认后的执行设置新期限。

后续 GENERATE_TESTS 只发送已批准的题面、输入规格和解题方案。Agent 只调用 test_plan，题库将结果合并到保存的版本，再进入下方质量检查。初审不等于发布，最终仍需 REVIEW_REQUIRED 和教师发布确认。历史整题结果不会因升级而自动重新执行。重试能否跳过初审由服务端返回的 retryFromTests 决定。

## 沙箱后审核

### 初审前的公开样例进度

正确性证据是模型提供的论证和平台组装的检查方案。随后，题库通过 APG 阶段事件依次报告 DRAFT_WAIT（等候沙箱名额）、DRAFT_STD_BUILD、DRAFT_STD_RUN、DRAFT_ALT_BUILD、DRAFT_ALT_RUN。两次运行分别累计已确认的公开样例组数，核对失败时停止计数。编译和取用名额各记一次。只发送状态、耗时和计数，不发送代码和样例内容。初审前的记录与正式数据的五项检查分别展示，不产生额外模型调用。

### 质量检查进度

每次候选验收从第 1 轮开始，修复后轮次递增。题库工作者通过原有租约和围栏在 APG 事件流追加本地检查事件，独立于模型请求计数。每条事件附带可选的 `quality` 对象，字段为 `round`、`completed`、`total`。记录只包含步骤、状态、数量和时间，不带输入、标准答案或沙箱诊断原文。Agent 上报的外部事件不能声明本地检查进度。

| 步骤 | 计数依据 |
|---|---|
| GENERATE_INPUTS | 已准备完成的输入组，生成器产物须通过重复执行校验 |
| MATERIALIZE | 草稿创建并通过样例的主标程，计 1 份 |
| INPUT_VALIDATION | 校验器实际接受的公开样例和正式测试总组数 |
| TEST_DATA_CHECK | 已计算并保存标准答案的正式测试组数 |
| DIFFERENTIAL_CHECK | 通过全部核对的其余程序份数 |

多程序核对按整份程序计数。主标程中的第一份负责生成答案，其余程序按序执行，任何一份中断都会停止本轮。0/3 表示三份中还没有一份完成全部核对。新任务的本地失败事件用 `rule` 记录 `REF_<语言>_<角色>_<范围>_<原因>`，例如 `REF_JAVA21_PRIMARY_HIDDEN_TIME`。范围为 BUILD、SAMPLE 或 HIDDEN，原因为 COMPILE、TIME、MEMORY、OUTPUT、RUNTIME、MISMATCH 或 UNAVAILABLE。事件中不含测试内容、实际输出、源码或原始诊断。历史任务缺少该字段时不推测语言或原因。

当判定来自可信的编译或运行结果且仍有修复预算，题库在 `feedback.solutionTarget` 中传递 language、role、scope 和 reason，repairTargets 仅为 SOLUTIONS。Agent 将题面、输入规格、解题方案和失败程序交给修复模型，仅接受一份匹配语言与角色且源码有变化的替换。题库再次检查，保留其他程序和原测试计划，重新执行完整质量检查。UNAVAILABLE 不触发算法修复。流程不调整判题时限。

本地步骤开始时写 STARTED，中途写 PROGRESS，完成时写 COMPLETED，异常退出写 FAILED。丢失租约的旧工作者不能补写终态。详情与 SSE 使用同一事件序号，抽屉仅汇总最新轮次，历史时间线保留各轮。没有子步骤事件的历史任务无法还原已完成数量。

### 审核协议

使用生成器时 checks 另带可选布尔值 `rescaled`。false 表示沙箱执行采用各描述项原有规模，true 表示至少一组因重复而调整。缺失表示旧端未报告。规模由调用方按从 1 开始的序号逐组传入，不要求生成器内再维护一份规模表。只有绑定数组长度且未调规模时才能确认每组输出的 n 与描述项一致。检查不保证构造目标、旋转方向或算法证明正确。

整题任务使用 `X-AI-Review: sandbox-v1`。生成和修复接口交付 `review.pendingSandbox=true` 的待校验候选。五项程序检查全部通过后保存实际检查结果并直接进入 REVIEW_REQUIRED。题库不调用 AI 语义审核，不写入模拟的 AI 同意结论。题意、算法证明和覆盖充分性由教师判断，发布仍需教师确认当前版本。旧任务的独立审核事件仍可在阶段记录中查看。

每次确定性失败进入修复前，先归档被拒草稿并移除对应的私有断点。题面影响 problem_draft 和 statement_samples，解法影响 primary_solutions 和 independent_solutions，其余目标各对应一个阶段。其他阶段恢复前仍需校验依赖摘要。修复不写回未经验证的模型补丁，恢复时重新生成缺失项。所有修复共享 AI_MAX_REPAIR_CALLS 和总期限。generationCalls 统计草稿生成和正式数据生成的工作流请求，repairCalls 统计修复请求。修复后重新执行程序检查，实际模型调用以 Agent 日志为准。

整题任务因 GENERATOR_DUPLICATE 或 GENERATOR_INVALID 失败时允许所属教师手动重试。初审事务在服务端保存 APPROVED_PACKAGE_V1 私有题包。存在对应批准记录时，retryFromTests=true，重试子任务沿用相同教师和请求的初审题包，直接进入 GENERATE_TESTS，不重新生成题面或标程。请求只附加白名单中的 _testRetry 错误码，不能由客户端指定已批准的题包。旧任务仅在初审预览完全一致、两次生成请求且未做修复时，允许从待沙箱校验的题包剔除旧生成器与测试数据后恢复。正式数据和所有检查重新执行，仍需教师终审。

无可核验初审题包时，重复输入从恢复副本移除 test_plan，输入规格不符同时移除 statement_samples 和 test_plan。后续阶段复用需要依赖摘要匹配，并重新初审。所有重试均保留原任务、次数上限、计费确认和幂等约束。

协商 cpp17-v1 后，大规模测试计划只携带生成器和参数。题库使用任务种子（缺省为 0）、从 1 开始的序号、总组数和规模，在沙箱各运行两次并比较换行规范化后的全文。再做输入校验、标程求解和多程序核对。生成器报错按 GENERATOR_ 前缀记录原因，禁止直接发布。阶段恢复复用校验通过且依赖摘要匹配的模型产物，沙箱执行仍需重新验证。

题库服务拥有业务任务和重试链，Python Agent 执行一次受限工作流。Java 不透明重发生成 POST，也不因切换 Nacos 实例而重放请求。模型超时、断线或 5xx 只能说明本地没有确定结果，不能证明提供方已取消或没有计费。

## 整题输入规格与阶段记录

整题生成与修复支持 InputSpec V2。省略 version 或传整数 1 表示 V1，保留旧的固定行宽。V2 在首个重复行之前的固定行中允许 INT 或 LONG 声明唯一 name。名称以 ASCII 字母开头，只含字母、数字、下划线，最长 32 字符。后续固定行可以只有一个带 countRef 的元素规则，引用前面已读整数作为该行宽度。数组元素逐一校验，长度按每份输入重新绑定，禁止负长度和前向引用。maxBytes、maxTotalTokens 和输入本身的限制继续生效。repeat=n 仍表示一行以上，精确重复次数与分组留待后续版本。

带调用身份的生题与修复请求在正常响应或受控失败响应的 _meta.stages 中携带最多 128 条开始和结束事件。eventIndex 从 1 开始，按事件发生顺序分配。题库服务校验任务、领取轮次、请求号和期限，拒绝冲突的重复序号。每个请求号在任务行锁下核对已保存的前缀，仅追加新事件。记录复用 oj_ai_generation_call，stage 以 APG: 开头，prompt 留空，raw_response 仅保存请求号、轮次和经过白名单筛选的阶段事实。未收到结束事件时不推测结果。

教师通过 GET /api/admin/problem-generations/{id} 查看自己任务的 stages 和 targetLanguages。sequence 按持久化顺序从 1 开始，attempt 表示领取轮次。startedMs 是 UTC 毫秒时间戳，结束时间由它加 durationMs 得到。status 取 STARTED、COMPLETED 或 FAILED。校验失败可以带 rule，只有公开题面样例允许返回 sample、line、expectedTokens、actualTokens。样例与行号从 1 开始。任务状态和计费边界仍以题库服务记录为准。

## 实时进度与恢复

题库服务在原生成 POST 等待期间约每秒向同一 Agent 实例请求一次 GET /v1/problems/progress，沿用 Agent 令牌和全套 X-AI 调用身份。该实例仅在处理对应请求时提供内存快照。查询失败会停止本次观察，最终响应仍能补齐记录。查询不占模型配额，不延长期限，也不触发重发。

教师订阅 GET /api/admin/problem-generations/{id}/events?after=N。网关透传 Cookie、Last-Event-ID 和 text/event-stream。首次使用详情的最后序号，断线后优先读取 Last-Event-ID。无效或越界游标收到 snapshot 和最新序号。有效游标只收到后续 stage，事件 id 等于 sequence。state 描述题库状态、业务阶段和已保存记录数。连接每 10 秒发送 heartbeat，约 45 秒用 renew 引导客户端重建。终态发送 terminal 后关闭。会话与归属持续复核，推送新状态前重新查询账号角色。收到 revoked 必须清除任务展示。

页面以阶段名计算完成数，按领取轮次、阶段名和开始时间合并同一执行的开始、结束记录。每个标程分支一次生成全部目标语言。重复序号忽略，发现序号缺口、连接关闭或连续 18 秒没有有效消息时回退到详情查询。查询不改变业务状态。

先部署题库服务，再升级 Agent。历史任务可返回空数组，旧页面可忽略该字段。回退时先停止 V2 生成并排空在途任务，保留 V2 候选供支持该版本的服务处理。无需迁移表或回填历史明文。

## 期限与调用边界

受理事务用数据库时间将 `deadline_at` 固定为当前时间加 `AI_TOTAL_BUDGET_MS`，默认 30 分钟。排队、等待 RabbitMQ、领取、模型调用、确定性验证均消耗同一业务预算。恢复或续租不会重置该期限；租约最多续到该期限。已过期的排队任务直接失败，不请求模型。

每次 Java→Python 工作流调用使用 `min(业务剩余时间, AI_AGENT_TIMEOUT_SECONDS)`；定向修复再受 `AI_REPAIR_BUDGET_MS` 约束。Java 限制完整响应体的大小及读取总时间，Python 用单调时钟将所有阶段、并行角色、提供方等待和完整响应体读取限制在剩余预算中。数据库时间差转换为相对剩余时间后才形成 HTTP 截止时间；Java 与 Python 主机仍应同步时钟。

生成与修复 POST 携带并回显以下请求头。Nacos 模式缺少或格式错误时，Python 在执行工作流前拒绝请求；过期请求返回 408。Java 验证有效响应的关联信息，错误关联按不确定结果处理，不能写入候选。

| 请求头 | 含义 |
| --- | --- |
| `X-AI-Protocol` | 当前协议为 `1` |
| `X-AI-Task` | `tcg_...` 或 `apg_...` 业务任务编号 |
| `X-AI-Attempt` | 当前数据库领取尝试序号 |
| `X-AI-Request` | 本次工作流调用的 UUID，每次阶段调用独立生成 |
| `X-AI-Deadline-Ms` | 本次调用的 Unix 毫秒截止时间 |

直连调试模式可省略整套请求头，此时只有 Python 本地工作流预算。生产微服务应启用发现和完整协议，Java/Python 同步升级。

`execution` 提供派发次数、领取次数、提取/生成/修复调用次数与人工重试次数；Python `_meta.workflow.attempts` 仍记录实际模型传输尝试，两者含义不同。界面以数据库计算的 `remainingMs` 显示处理中任务的剩余时间，随任务查询刷新，避免浏览器与数据库时钟偏差导致截止日期误导；`deadlineAt` 保留用于审计。生成默认最多一次，Java 定向修复默认最多一次；Python 原有明确 schema 失败后的有限修复仍受模型次数和时间预算约束。它们均与判题重试配额独立。

## 提供方总并发

Java 的并发限制约束有效业务领取，Agent 本地信号量约束本进程模型连接。使用同一提供方账号的所有 Agent 还必须配置相同的 `LLM_QUOTA_REDIS_URL`、`LLM_QUOTA_SCOPE` 和 `LLM_PROVIDER_MAX_CONCURRENT`，默认提供方上限为 4。Nacos 模式必须配置 Redis 地址。独立账号应使用独立 scope；同账号使用不同 scope 会失去总量约束。平台外发往该账号的调用不在此配额内。

部署前，在私有环境中加载 Agent 配置，并在确认提供方没有在途请求后初始化一次：

```powershell
# 从 agent/ 执行；脚本只加载本机 .env，不把凭据放入命令参数。
.\start-agent.ps1 -Action quota-init -ConfirmProviderIdle
.\start-agent.ps1 -Action quota-list
```

Redis Lua 原子领取许可。完整收到确定结果后释放；本地超时、断线、5xx 或进程崩溃时保留许可，不设置 TTL，不把租约到期当作远端取消。容量已满且尚未调用任何模型时返回 429；工作流已调用过模型则返回不确定失败，禁止从头自动再生成。Redis 不可用、状态丢失或各副本上限不一致时拒绝新模型请求，不自动重建空配额。

运维必须通过提供方记录等方式核对远端确已结束，再定向释放 `list` 中对应的许可：

```powershell
.\start-agent.ps1 -Action quota-release -Permit <许可UUID> -ConfirmProviderFinished
```

费用确认与释放许可是两件事。教师允许重新生成不会自动释放仍可能运行的旧请求。若无法核对提供方结束，保留许可并等待人工处理。Redis 持久化与恢复策略须保留该状态；丢失状态后只有确认提供方空闲才能重新初始化。

业务模型请求仅对明确的提供方 429、明确不支持结构化格式的拒绝进行有限重试/降级；超时、断线、5xx 不自动重放。教师主动发起的最小能力检查沿用独立的有限探测预算；就绪探针不调用模型。

## 整题阶段断点

教师初审前的 correctness_evidence 等待校验器、主标程和独立解的结构校验完成。证据断点摘要还绑定三者的完整内容以及证据输出约定。说明相同而源码改变也必须重新生成证据。旧断点按阶段摘要分别判定，不增加模型调用上限。仅重复一个结束花括号且本地恢复后验证通过的返回按一次成功调用计费统计。

仅生题 GENERATE 允许保存八种产物，分别是题目草稿、题面与样例、解题方案、正确性证据、Validator、主标程、独立标程和测试数据计划。当前数据阶段名为 test_plan。独立审核和定向修复不复用，Java 对恢复的题目包重新验收。教师仍须确认发布。

题库服务在生成 POST 和同实例进度查询中携带 X-AI-Checkpoint=1。Agent 仅对通过内部令牌和调用身份校验的 apg_ 请求启用。进度响应的 checkpoint 和最终响应的 _meta.checkpoint 为私有数据。X-AI-Saved-Events 对应已接收事件数，进度未变化时省去重复传输。Java 在解析题包前移除该字段，并保持原题包大小限制。生成请求携带断点时上限 2 MiB，版本 1 的断点最多 768 KiB。放不下的阶段不会保存。

题库服务在租约、围栏和请求号校验后以任务行锁串行写入 oj_ai_generation_call。RESUME_V1 的 raw_response 保存私有产物，APG: 前缀只用于安全事件。断点含未公开源码、题面和隐藏输入，按候选题包同等级保护，不用于日志、运行时详情或浏览器回放。受理人工重试时，原任务与子任务必须拥有相同教师和请求指纹，事务内复制断点。旧任务状态与原有结果不变。详情只提供 resumeCandidateCount 供估算，实际复用以 REUSED 事件为准。未收到或未提交的阶段无法恢复。

子任务通过请求根字段 _resume 传入断点。Agent 在解析教师需求前取走该字段。每个阶段按版本、阶段名、规范化请求和依赖产物、输出规格、系统提示计算 SHA-256，核对输出摘要并重新执行校验。题面另核对难度和语言，主标程与独立解仍合并检查。摘要变化、损坏或验证失败时重新生成该阶段。复用只消耗本轮时间，不占模型调用数。恢复时缺失或失效内容阶段各执行一次，独立审核仍有原有的受限修复预算。

每次生成或定向修复由题库端传入 X-AI-Model-Limit，Agent 取其与工作流上限的较小值。阶段共享当次调用的计数和截止时间，人工重试另受任务链上限约束。模型请求超时、断线或 5xx 不自动重发。领取后派发前退出可在租约过期后恢复。已持久化调用边界后进程退出按结果不确定处理，即使请求可能没有到达提供方也需人工确认。

先升级 Agent，再部署题库服务及前端。旧任务无断点时显示从头生成，仍需确认计费。回退先排空工作者并回退题库服务，再切回旧 Agent，保留私有行供兼容版本读取。无需新增表或回填历史回答。

## 教师人工重试

原教师可手动重试 UNCERTAIN 任务，以及因生成器重复输入或输入规格不符、明确审核失败、通用生成校验失败（AI_TASK_FAILED）或交叉核对失败（REF_ 枚举）而进入 FAILED 的整题任务。整题详情的 retryable 表示该状态和失败原因是否支持人工重试。已有子任务时查看子任务，次数耗尽时提示上限。提交仍需核对费用并确认，后端会再次校验资格。

通用失败无法定位哪一份产物有误，重试不复制原断点，避免复用错误样例。交叉核对失败排除对应角色的程序和测试计划。原记录保持不变，子任务仍需通过公开样例验证和教师初审。

```http
POST /api/test-case-generations/{id}/retry
POST /api/admin/problem-generations/{id}/retry
Idempotency-Key: <一次人工操作的稳定键>
Content-Type: application/json

{"confirmPossibleCharge":true,"reason":"已核对提供方记录，决定重新生成"}
```

接口返回 `202` 与新任务编号。新任务重新准入并获得独立期限，保留 `rootGenerationId`、`parentGenerationId` 与原因。源任务保持原状态，关联 `retryGenerationId`。测试阶段续跑仅复用已初审内容，仍需完整验证与教师终审。题目版本已变化时不沿用旧测试点请求，请从当前题目发起生成。

同一源任务只允许一个子任务；重复提交同一键和原因返回同一个子任务，不同键或不同原因返回冲突。浏览器在网络结果未确认时保留键和请求内容，再次核对同一请求。每条任务链默认最多 3 次人工重试，不能通过重试接口无限分叉。旧任务及其迟到响应不能覆盖新任务，旧的不确定候选不能保存、晋升或发布。

| 配置 | 默认 | 含义 |
| --- | --- | --- |
| `AI_TOTAL_BUDGET_MS` | `1800000` | 从受理开始的完整业务预算 |
| `AI_REPAIR_BUDGET_MS` | `300000` | 单次 Java 定向修复工作流上限 |
| `AI_MAX_REPAIR_CALLS` | `1` | 每轮 Java 定向修复调用上限，0 禁用 |
| `AI_MAX_PROBLEM_MODEL_CALLS` | `64` | 每次整题生成或定向修复的模型调用上限，可设 1 至 64 |
| `AI_MAX_MANUAL_RETRIES` | `3` | 每条业务任务链的人工重试上限，0 禁用 |

升级沿用[离线备份和迁移流程](durable-ai-tasks.md#配置与部署)，先停止旧 AI worker。迁移为旧记录补齐期限和所属用户，并保留原状态、计数和关联；重复执行不延长期限。接口的幂等只保证平台业务受理，不承诺提供方恰好计费一次或支持远端取消。
