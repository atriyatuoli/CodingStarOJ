# 学生解题教练

学生从本人的普通练习 WA 提交进入辅导，勾选授权后开始分析。源码和公开题面会发送给服务端配置的模型。学校应在启用试点前告知学生所选供应商、处理地点及其数据政策。平台保留辅导记录七天，学生可提前撤回并删除；本地删除范围是平台保存的辅导记录，模型供应商的处理取决于部署条款。

## 学生直接提问

学生可从题目页或导航进入 /coach，输入题号并预览题面。新会话首次发送前确认处理政策。勾选引用只对当前轮生效。学生可以添加自己的同题、普通、已完成练习提交，或粘贴代码片段，不会执行程序。题面与提交源码由所属服务实时读取，教练表只保存提交编号及题面引用标记。学生输入的问题和片段也属于会话内容。自创建起七天到期，删除级联清理问答。用于限流的独立计数只保留用户编号和时间，一天后清理。

- GET /api/coach/practice/eligibility?problemKey=… 成功返回 allowed 和 userId。内部题库 GET /internal/coach/problems/topic?problemKey=… 按题号校验公开和竞赛条件，返回数值 problemId 与 statement。提交内部接口只有 oj-coach 可选 reference=true 引用非 WA 练习。
- /api/coach/chat 下 GET /preview?problemKey=… 可选 submissionId，返回 statement、providerDisclosure、sourceCode。根路径 GET 列出本人未过期会话的编号、题号及到期时间，便于限制期撤回。根路径 POST 提交 problemKey、consent、providerDisclosure 和 requestId。页面对未确认的同一创建或提问复用各自请求号。创建按用户和请求号在会话存续期去重，换题或披露变更拒绝重放，旧客户端省略创建请求号时仍可创建但无法去重。
- /{id} 支持 GET、DELETE 和 POST。每轮 POST 使用 requestId、question、statement 布尔值及可空的 submissionId、snippet。重复键且载荷一致时只确认已有轮次。/{id}/events 提供短连接 SSE 状态流。刷新通过 GET 恢复，排队或运行超过五分钟标记失败，不自动重发。与 WA 分开计算并发、每日次数和会话次数，各沿用相同配置数值，聊天每段最多 64 轮。
- 内部 POST /v1/coach/chat 沿用 Agent 鉴权、截止时间和关联头。只接受 question、statement、sourceCode、snippet 和 history。按持久化会话号和轮次派生稳定请求 UUID。仅派发仍在运行且未超期的领取轮次，只使用此前完成轮次作为记忆。纠正轮保留全文，其他早期问题保留首尾、思路、目标、来源和已给提示，最近三轮保留全文。返回 message、idea、goal、mode。默认本地按常见思路提供引导，无法判断任意代码正确性。显式配置 AGENT_COACH_LOCAL_FREE=true 且服务为已确认免费、不转发的本机兼容端点时，每轮最多请求一次。模型可结合学生纠正、当前引用和历史生成自然语言点拨及一个具体追问，同时标记思路和目标。只接收结构正确、最多 160 字的中文纯文本。拒绝额外字段、明显答案、代码、链接与推理标记，文本检查无法保证识别所有语义变体。预算不足或校验失败时回到本地提示。换例子时本地优先引用本轮题面中未展示的简短数字样例，缺少样例时请学生提供。外部付费端点关闭。
- 上线前按下文顺序迁移、授权并校验新增的 oj_coach_chat、oj_coach_chat_receipt、oj_coach_turn、oj_coach_chat_usage，旧库可重复执行。回退前先停用聊天入口，等待执行结束并保留清理程序至最后一条记录过期，再按先子后父顺序处理空表及新增权限。

## 服务和数据

浏览器经网关访问 `oj-assignment` 和 `oj-coach`。作业服务管理名单、题目、时间和审计。教练服务管理会话、授权及异步任务，经内部接口核对作业限制、提交归属与当前题目权限。已有的 `oj-agent` 接受内部教练请求，向配置好的模型请求诊断方向或候选输入。学生确认候选后，题库服务在隔离沙箱中执行程序，并结合该次提交的评测依据核验结果。浏览器无法自选标程、上传另一份源码或指定任意 stdin 调用标程。

同题竞赛发布后到结束前对学生关闭辅导。活动作业限制仅适用于其学生、题目和时间窗口。题库取得沙箱名额后，每次发起编译、运行以及交付前都会核对当前提交、题目可见性，并向教练服务查询该 RUN 任务的实时执行权限。沙箱名额耗尽时立即返回繁忙。学生撤回授权、作业限制生效、任务过期或无法核验权限时，后续步骤停止，已发出的沙箱调用可能运行至结束。限制中的学生仍可删除自己的会话。

教练表放在独立的逻辑数据库中，可复用现有 MySQL 实例。原四个业务服务的迁移会校验各自的表集合；单独存储避免教练上线改变已有数据库的离线迁移和权限校验。运维应将教练库纳入备份及恢复演练，源码和隐藏测试集仍由各自所属服务保管。

## 部署与试点

1. 升级用户、提交、题库和 Python Agent。旧教练停写后按下文完成授权交接，启动 `assignment-service` 和新版 `coach-service`，再切换网关和前端。Python 使用仓库哈希锁安装 LangGraph 依赖。Java 显式迁移教练表，配置专用运行账号，仅向所属表授予业务权限。
2. 教练服务用 `COACH_DB_URL`、`COACH_DB_USERNAME`、`COACH_DB_PASSWORD`，作业服务用 `ASSIGNMENT_DB_URL`、`ASSIGNMENT_DB_USERNAME`、`ASSIGNMENT_DB_PASSWORD`。两个 URL 指向同一教练逻辑库，分别使用独立账号。两服务共享既有登录会话配置。用户、题库和作业服务配置 `INTERNAL_ASSIGNMENT_TOKEN`，教练与作业服务间的限制查询使用 `INTERNAL_COACH_TOKEN`。`AI_AGENT_TOKEN` 与 Python 内部 HTTP 鉴权配置匹配。凭据经部署环境注入。
3. 作业服务默认端口 8088，教练服务默认端口 8087。直连调试时用 `ASSIGNMENT_SERVICE_BASE_URL` 指定作业服务地址，网关用 `ASSIGNMENT_ROUTE_URI`，默认通过服务发现访问 `lb://oj-assignment`。通过网关访问学生端和教师端，保留原有会话、CSRF、内部服务鉴权及服务发现配置。
4. 在私有配置中填写 `COACH_PROVIDER_DISCLOSURE`，说明实际模型供应商及源码处理政策。用 `COACH_PILOT_USER_IDS` 限定首批试点学生，设置 `COACH_MAX_CONCURRENT`、`COACH_DAILY_USER_LIMIT`、`COACH_DAILY_TOTAL_LIMIT` 和 `COACH_SESSION_LIMIT`。Python 的 `AGENT_COACH_MAX_CONCURRENT_REQUESTS` 单独限制学生教练请求。准备好正式判题所需的剩余容量后再设置 `COACH_ENABLED=true`。

题库以现有 `INTERNAL_PROBLEM_TOKEN` 调用教练私网接口 `GET /internal/coach/runs/{taskId}/permission`。两服务均需配置该凭据。开启服务发现时题库查找 `oj-coach`，直连部署时从题库配置 `COACH_SERVICE_BASE_URL`，默认地址为 `http://127.0.0.1:8087`。

从后端根目录运行以下离线部署命令。迁移环境文件应包含目标 MySQL 地址、迁移账号、应用账号来源 `APP_DB_ACCOUNT_HOST` 和两组专用账号配置，参考 [迁移模板](../scripts/migration.env.example)。数据库名 `COACH_DATABASE` 默认是 `codingstar_coach`，应与 JDBC 配置一致。

```powershell
python scripts/coach_service_database.py migrate --env-file $migrationEnvFile
python scripts/coach_service_database.py grant --env-file $migrationEnvFile
python scripts/coach_service_database.py verify --env-file $migrationEnvFile
./scripts/run-service.ps1 -Service assignment-service -Action start -EnvFile $serviceEnvFile
./scripts/run-service.ps1 -Service coach-service -Action start -EnvFile $serviceEnvFile
```

`migrate` 依次应用两份建表文件，沿用原表名和数据。`grant` 先授予作业账号四张 `oj_coach_assignment*` 表的读写权限，再将教练账号收敛到其余 12 张表。`verify` 检查完整授权集合和双向越权读取。只回退到合并版本时，停止新服务写入，运行 `python scripts/coach_service_database.py restore-combined --env-file $migrationEnvFile`，确认原教练账号恢复全部权限后再切回旧版教练与网关。此操作保留数据和作业账号。`rollback-grants` 会撤销两个账号的全部表权限，仅用于下线。

在独立辅导队列中仅传递任务标识。消息确认、任务领取和执行结果分别保存。关闭功能后仍须运行清理程序，使已过期的记录按期删除。

教练启用时使用同名持久化直连交换机和队列 `codingstar.coach.v1`，路由键为 `coach`。上线前将该资源名加入应用账号在当前 RabbitMQ vhost 的 configure、write、read 白名单，保留原判题、榜单和 AI 配置。默认命名可用 `^codingstar[.](judge|leaderboard|ai|coach)[.]v1$`，无需开放默认交换机。重新连接后核对队列和消费者。已有队列中的任务保留。

## 试点验收

- 准备两个学生账号、一名教师、一份公开练习题及一条本人 WA 提交。确认学生可以从提交页授权；另一名学生访问同一 URL 时无法取得辅导内容。
- 依次获取诊断、申请自测例子，确认点击运行之前没有沙箱调用。保留学生实际输出与可信预期作为两种不同数据；缺少合法性或固定版本依据时界面只展示自测结果。
- 运行中给该学生登记同题作业，检查结果交付和历史查询；另一名学生不受该作业影响。作业截止但同题仍有生效竞赛限制时，继续关闭。
- 刷新页面应恢复可访问的会话。撤回并删除后，旧会话链接失效，原提交仍可查询；停用教练时正式提交仍可使用。
- 观察核验成功的反例数与自测运行数、各阶段耗时、配额拒绝和普通判题延迟。由试点教师收集学生是否能解释错误原因的反馈，单次通过率不能代替教学评价。

## WA 运行账本和离线回放

部署前重新执行上面的 migrate、grant、verify，新增表 `oj_coach_execution`。先升级 Python，确认教练专用进程只接入本机免费且不转发的受控模型，再启用新版教练服务。不要混用旧版 Agent。显式配置 `AGENT_COACH_LOCAL_FREE=true`、`LLM_BASE_URL=http://127.0.0.1:端口/v1`、本地模型名称和专用测试凭据。该进程禁用环境代理。默认拒绝模型派发，远程地址即使声明免费也拒绝。未授权付费端点。

WA 和聊天共用的模型入口在 `AGENT_COACH_LEDGER`（默认 `.runtime/coach.sqlite3`）按内部请求 UUID 预留。把该文件放在本机持久目录并限制权限。同一部署的进程共用一个文件。SQLite 写事务先占用最坏费用，确认返回后只结算一次，异常保留预留。Agent 不知道学生是否收到结果，故采用更严格的累计 1 元上限，不因模型回复释放已花费用。当前仅放行最坏费用为零的调用。真实账单及跨机器付费额度未验证。

WA 每次领取在准入锁内写入一行。每任务最多一次模型调用或一次沙箱验证。同一候选已完成的 RUN 复用任务。RUN 需本人确认，任务过期后清理程序标为 UNCERTAIN，禁止重发或接受迟到结果。成功交付、任务终态和结算共同提交。内部 step 返回 usage（model、inputTokens、outputTokens、effective），不向浏览器传递。缺失 Token 保留 NULL。按会话对回答和候选组合去重，拒答、未确认交付、空回复和 RUN 不计有效回答。模型和工具错误可在 reason 查看，包括 BUDGET、BUSY、INVALID、TIMEOUT、DENIED。故障时不能确认的费用为 NULL，按预留记入窗口。

管理员从仓库根目录以只读账号导出七日内的状态和步骤摘要，按任务 UUID 回放。保留完整文件以核对滚动窗口。离线脚本只读标准输入，省略 --task 可查看全部事件。快照不含用户、源码、输入输出或模型推理。遵守七日清理期限。

```powershell
Get-Content back-end/CodingStarOJ/coach-service/src/main/resources/coach-replay.sql | mysql --login-path=coach-reader --batch codingstar_coach | Set-Content -Encoding ascii coach.tsv
Get-Content coach.tsv | python agent/tools/coach_replay.py --task $taskId
```

费用核对示例（模拟，单位为百万分之一元）

| 场景 | 预留 | 实际 | 有效回答 | 回放 |
| --- | ---: | ---: | ---: | --- |
| 受控提示及相同提示重复一次 | 0 | 0 | 1 | DONE |
| 超时后旧进程返回 | 0 | 未知 | 0 | UNCERTAIN |
| 1001 次回答各 999，第二次前另有超时 | 每次 1000，超时 1001 | 超时未知 | 1001 | peakMicro=1000001，退出码 2 |

窗口按完成时间和任务号排序，累计距最近一千次有效回答起点以来的全部费用，包含期间失败及尾部待确认费用。fullWindow=false 表示不足一千次。回放重建状态和用量，不重建学生内容或重跑模型、程序。

## WA 预测与核验

先按部署命令重新 migrate、grant、verify，新增 oj_coach_prediction，旧会话无预测也能读取。升级题库、教练和前端。POST /api/coach/sessions/{id}/prediction 需要 CSRF、学生本人和有效会话。传 candidateId 和 prediction（最多 512 个 UTF-16 码元）。成功返回空数据，重查会话取得 prediction 和 runRequested。未预测为 null，跳过为空串。保存覆盖当前候选，撤权或过期清理会话时级联删除。预测不传给模型。提交运行后冻结，旧客户端直接 RUN 视作未预测。相同候选运行失败或结果未知也不重新派发，要重新申请例子并确认。修正栏仅供当前页面草稿，不保存或自动评分。

内部题面接口 GET /internal/coach/problems/{problemId} 在标题和完整题面匹配本地距离练习时返回 distanceVersion（当前评测版本）。提交绑定版本相同才使用三组手写输入及本地初始提示，缺失或不符时按普通 WA 处理。版本在处理期间变化时停止交付该轮。题库将这三个固定输入视为经人工核对的合法输入，要求题面和当前评测版本仍匹配，再使用原有沙箱和全部绑定标程核验。无核验输出时不进行归因。三组依次循环，申请下一例前需要运行当前例。后续点拨或解释失败、超时都保留本例已有的实际输出、预期输出和验证标记。

### 双账号演示与离线证据

按下方导入说明准备练习，学生甲提交只比较首尾两个间距的程序并取得 WA（新版导入脚本已带区分用例，旧演示题请先由教师补充测试）。甲授权并申请例子。乙打开甲的会话或尝试保存预测应被拒。甲分别手算 1、2，保存、刷新，再单独确认运行，两次一致仍提示存在歧义。第三组 1 2 1 1 2 1 可跳过预测，程序给 2 而标程给 1，观察修正追问。撤权后旧会话不可访问。测试期间可设置同题作业或推进时钟检查拒绝。

离线 CoachSessionTests 用两个模拟身份和 H2 检查预测、跳过、重复、撤权及三轮追问，CoachProblemHttpTests 用模拟沙箱核对题面变更与预期降级，studentCoachPanel.test.mjs 用模拟 HTTP 操作 Vue。research/audit.py 本地对照 8,010 个数组全部一致，单例最多区分六种实现中的五种，前两例仍不能排除只看首尾间距的额外实现。未做真实双账号、Docker、MySQL 或教学试点。测试未调用付费 API。

## 独立作业

- 教师从管理后台的「作业管理」进入 /admin/assignments。选择学生账号、公开练习题和时间，一次布置即可生效。原 /admin/coach/assignments 书签跳转到新页面。管理接口仍为 /api/admin/coach/assignments，由本人创建、列表、修改和撤回，沿用教师权限、CSRF 校验与操作审计。
- 学生在 /assignments 查看本人作业。GET /api/coach/assignments 只接受学生会话，用户编号来自服务端。返回结果中的每项包含 id、title、startsAt、endsAt 和 problems。题目只包含字符串 problemKey 和 title。题库按当前可见性过滤，所有题目都不可见时仍展示作业名称和空题单。不返回学生名单、数值题目主键、标程或提交源码。作业列表独立于教练开关和试点名单。
- 以服务器时间为准，从开始时刻起展示作业。进行期间禁止目标学生在对应题目上使用教练问答、历史内容、题目页推导及本人 WA 辅导。仍允许普通提交、自测和撤回已有授权。截止时结束本次限制，已截止作业可回看。撤回作业将移除本次记录，保留审计。其他生效中的作业和竞赛继续独立限制。
- 网关优先将师生作业接口路由到 `oj-assignment`。作业服务以自己的身份调用用户服务和题库服务。教练服务经 `GET /internal/assignments/restriction?userId=…&problemId=…` 查询当前限制，传入数值主键。仅接受成功响应中的布尔值，无法确认时暂停相应辅导。作业服务无需依赖教练或模型即可运行。
- 题库内部 POST /internal/coach/problems/assignment-targets 保留 problemIds，新增可见题目的 problems 信息。作业服务依赖此字段。未增加数据库表或回填。旧登记记录沿用原时间及成员，已开始的作业名称会向对应学生显示，上线前应检查旧名称是否适合公开给学生。
- 验收时用两个学生核对成员隔离，检查开始前、开始时、截止时和同题作业重叠。分别从题目页、WA 页面、直接问答接口验证受限，确认正常提交可用。结束后再检查其他限制是否仍生效。

## 内部离线评测

评测由研发人员使用[离线命令](../../../agent/coach_eval/SINGLE_TURN.md)运行。教师后台不提供盲评功能，旧页面书签返回管理首页，列表、投票与导出接口已移除。部署时使用干净的构建产物，避免旧控制器残留。历史 oj_coach_review 表和记录保留，无须删除、回填或导出。

## 题目页本地练习

GET /api/coach/practice/eligibility?problemKey=题号 仅接受学生身份。通过试点、题目可见性、竞赛与作业检查后，返回 Result 包装的 allowed=true、userId。拒绝或服务失败时页面不提供练习。页面打开时和随后每隔 30 秒刷新资格，已加载内容不具备即时撤回保证。此接口不授权执行或读取标程。学生另外点击运行自测时，题库自测服务照常检查身份与题目权限。练习不向模型发送材料，笔记只保存在本机。详见[本地演示](../../../front-end/tests/model-practice.md)。
