# 学生解题教练

学生从本人的普通练习 WA 提交进入辅导，勾选授权后开始分析。源码和公开题面会发送给服务端配置的模型。学校应在启用试点前告知学生所选供应商、处理地点及其数据政策。平台保留辅导记录七天，学生可提前撤回并删除；本地删除范围是平台保存的辅导记录，模型供应商的处理取决于部署条款。

## 学生直接提问

学生可从题目页或导航进入 /coach，输入题号并预览题面。新会话首次发送前确认处理政策。勾选引用只对当前轮生效。学生可以添加自己的同题、普通、已完成练习提交，或粘贴代码片段，不会执行程序。题面与提交源码由所属服务实时读取，教练表只保存提交编号及题面引用标记。学生输入的问题和片段也属于会话内容。自创建起七天到期，删除级联清理问答。用于限流的独立计数只保留用户编号和时间，一天后清理。

- GET /api/coach/practice/eligibility?problemKey=… 成功返回 allowed 和 userId。内部题库 GET /internal/coach/problems/topic?problemKey=… 按题号校验公开和竞赛条件，返回数值 problemId 与 statement。提交内部接口只有 oj-coach 可选 reference=true 引用非 WA 练习。
- /api/coach/chat 下 GET /preview?problemKey=… 可选 submissionId，返回 statement、providerDisclosure、sourceCode。根路径 GET 列出本人未过期会话的编号、题号及到期时间，便于限制期撤回。根路径 POST 提交 problemKey、consent、providerDisclosure 和 requestId。页面对未确认的同一创建或提问复用各自请求号。创建按用户和请求号在会话存续期去重，换题或披露变更拒绝重放，旧客户端省略创建请求号时仍可创建但无法去重。
- /{id} 支持 GET、DELETE 和 POST。每轮 POST 使用 requestId、question、statement 布尔值及可空的 submissionId、snippet。重复键且载荷一致时只确认已有轮次。/{id}/events 提供短连接 SSE 状态流。刷新通过 GET 恢复，排队或运行超过五分钟标记失败，不自动重发。与 WA 分开计算并发、每日次数和会话次数，各沿用相同配置数值，聊天每段最多 64 轮。
- 内部 POST /v1/coach/chat 沿用 Agent 鉴权、截止时间和关联头。只接受 question、statement、sourceCode、snippet 和 history。按持久化会话号和轮次派生稳定请求 UUID。仅派发仍在运行且未超期的领取轮次，只使用此前完成轮次作为记忆。纠正轮保留全文，其他早期问题保留首尾、思路、目标、来源和已给提示，最近三轮保留全文。返回 message、idea、goal、mode。默认本地按常见思路提供引导，无法判断任意代码正确性。按下文显式启用本机模型或 Ollama Cloud 后，每轮最多请求一次。模型可结合学生纠正、当前引用和历史生成自然语言点拨及一个具体追问，同时标记思路和目标。只接收结构正确、最多 160 字的中文纯文本。拒绝额外字段、明显答案、代码、链接与推理标记，文本检查无法保证识别所有语义变体。预算不足或校验失败时回到本地提示。换例子时本地优先引用本轮题面中未展示的简短数字样例，缺少样例时请学生提供。其他远程端点关闭。
- 上线前按下文顺序迁移、授权并校验新增的 oj_coach_chat、oj_coach_chat_receipt、oj_coach_turn、oj_coach_chat_usage，旧库可重复执行。回退前先停用聊天入口，等待执行结束并保留清理程序至最后一条记录过期，再按先子后父顺序处理空表及新增权限。

## 服务和数据

浏览器经网关访问 `oj-coach`。教练服务拥有会话、授权、作业限制及异步任务，经内部接口核对提交归属与当前题目权限。已有的 `oj-agent` 接受内部教练请求，向配置好的模型请求诊断方向或候选输入。学生确认候选后，题库服务在隔离沙箱中执行程序，并结合该次提交的评测依据核验结果。浏览器无法自选标程、上传另一份源码或指定任意 stdin 调用标程。

同题竞赛发布后到结束前对学生关闭辅导。活动作业限制仅适用于其学生、题目和时间窗口。题库取得沙箱名额后，每次发起编译、运行以及交付前都会核对当前提交、题目可见性，并向教练服务查询该 RUN 任务的实时执行权限。沙箱名额耗尽时立即返回繁忙。学生撤回授权、作业限制生效、任务过期或无法核验权限时，后续步骤停止，已发出的沙箱调用可能运行至结束。限制中的学生仍可删除自己的会话。

教练表放在独立的逻辑数据库中，可复用现有 MySQL 实例。原四个业务服务的迁移会校验各自的表集合；单独存储避免教练上线改变已有数据库的离线迁移和权限校验。运维应将教练库纳入备份及恢复演练，源码和隐藏测试集仍由各自所属服务保管。

## 部署与试点

1. 升级网关、用户、提交、题库和 Python Agent，再部署 `coach-service`。Python 使用仓库哈希锁安装 LangGraph 依赖。Java 显式迁移教练表，配置专用运行账号，仅向所属表授予业务权限。
2. 教练服务使用独立的 `COACH_DB_URL`、`COACH_DB_USERNAME`、`COACH_DB_PASSWORD`，与业务服务共享既有登录会话配置。为内部调用单独配置 `INTERNAL_COACH_TOKEN`；`AI_AGENT_TOKEN` 与 Python 内部 HTTP 鉴权配置匹配。凭据经部署环境注入。
3. 使用已有后端运行脚本的 `-Service coach-service` 启动服务。默认端口 8087。通过网关访问学生端和教师端，保留原有会话、CSRF、内部服务鉴权及服务发现配置。
4. 在私有配置中填写 `COACH_PROVIDER_DISCLOSURE`，说明实际模型供应商及源码处理政策。用 `COACH_PILOT_USER_IDS` 限定首批试点学生，设置 `COACH_MAX_CONCURRENT`、`COACH_DAILY_USER_LIMIT`、`COACH_DAILY_TOTAL_LIMIT` 和 `COACH_SESSION_LIMIT`。Python 的 `AGENT_COACH_MAX_CONCURRENT_REQUESTS` 单独限制学生教练请求。准备好正式判题所需的剩余容量后再设置 `COACH_ENABLED=true`。

题库以现有 `INTERNAL_PROBLEM_TOKEN` 调用教练私网接口 `GET /internal/coach/runs/{taskId}/permission`。两服务均需配置该凭据。开启服务发现时题库查找 `oj-coach`，直连部署时从题库配置 `COACH_SERVICE_BASE_URL`，默认地址为 `http://127.0.0.1:8087`。

从后端根目录运行以下离线部署命令。迁移环境文件应包含目标 MySQL 地址、迁移账号及专用教练账号配置；数据库名 `COACH_DATABASE` 默认是 `codingstar_coach`，应与 JDBC 配置一致。

```powershell
python scripts/coach_service_database.py migrate --env-file $migrationEnvFile
python scripts/coach_service_database.py grant --env-file $migrationEnvFile
python scripts/coach_service_database.py verify --env-file $migrationEnvFile
./scripts/run-service.ps1 -Service coach-service -Action start -EnvFile $serviceEnvFile
```

在独立辅导队列中仅传递任务标识。消息确认、任务领取和执行结果分别保存。关闭功能后仍须运行清理程序，使已过期的记录按期删除。

## 试点验收

本地隔离环境中可用 `scripts/coach_access_smoke.py --local-demo` 检查网关。运行前在测试进程提供 `SMOKE_STUDENT_PASSWORD`、`SMOKE_TEACHER_PASSWORD`、`SMOKE_OUTSIDER_PASSWORD`。脚本固定使用回环地址和演示账号，首次需要新建非试点学生时加 `--register-outsider`。只在独立演示库运行，预先发布 P00002、配置服务商披露并仅允许演示学生 student 试点。

多轮问答复测至少包含学生纠正思路、复述已有提示、连续没听懂、手算转循环与主动暂停。单轮只请求一次模型。题面限定单个整数目标和时会检查部分显式冲突，不能保证识别所有改写。修改策略后按[离线对照说明](../../../agent/coach_eval/SINGLE_TURN.md)单独运行开发批次，线上不逐轮生成评测报告。

普通 WA 候选运行后若仅有学生实际输出，学生再次申请例子时优先给出与上次不同的短数字题面样例。保留原始末尾换行，重新生成候选编号，不沿用旧的预测和运行授权。题面文本不能证明样例合法，仍由题库服务对照提交绑定版本、当前公开状态和标程进行核验。没有合适的公开样例时继续请求模型。跨语言用例见[独立沙箱复测](../coach-service/src/test/resources/wa-pairs/README.md)。

- 准备两个学生账号、一名教师、一份公开练习题及一条本人 WA 提交。确认学生可以从提交页授权；另一名学生访问同一 URL 时无法取得辅导内容。
- 依次获取诊断、申请自测例子，确认点击运行之前没有沙箱调用。保留学生实际输出与可信预期作为两种不同数据；缺少合法性或固定版本依据时界面只展示自测结果。
- 运行中给该学生登记同题作业，检查结果交付和历史查询；另一名学生不受该作业影响。作业截止但同题仍有生效竞赛限制时，继续关闭。
- 刷新页面应恢复可访问的会话。撤回并删除后，旧会话链接失效，原提交仍可查询；停用教练时正式提交仍可使用。
- 观察核验成功的反例数与自测运行数、各阶段耗时、配额拒绝和普通判题延迟。由试点教师收集学生是否能解释错误原因的反馈，单次通过率不能代替教学评价。

## WA 运行账本和离线回放

部署前重新执行上面的 migrate、grant、verify，新增表 `oj_coach_execution`。先升级教练服务，再升级 Agent。默认不向模型派发教练请求。两种配置任选其一。

- 本机模型使用 `AGENT_COACH_LOCAL_FREE=true` 和 `LLM_BASE_URL=http://127.0.0.1:端口/v1`，只允许已确认免费、不转发的本机服务，禁用环境代理。
- Ollama Cloud 使用 `AGENT_COACH_OLLAMA_CLOUD=true` 和 `LLM_BASE_URL=https://ollama.com/v1`，复用私有配置中的 `LLM_MODEL` 和 `LLM_API_KEY`。在开放学生流量前更新 `COACH_PROVIDER_DISCLOSURE` 并重新征得同意，说明问题、历史、引用的题面和代码、诊断所需的输入输出可能发送至 Ollama Cloud。修改后重启相关服务。

WA 和聊天共用 `AGENT_COACH_LEDGER`（默认 `.runtime/coach.sqlite3`），按内部请求 UUID 去重。使用受限的持久目录，同一部署的进程共用一个文件。订阅调用单独记录模型，沿用并发和请求限制，不适用人民币累计上限。WA 的 `OLLAMA_CLOUD` 记录保留可用的 token 数，实际金额为空。回放包含未定价订阅或未确认调用时金额显示 null，退出码为 3，无法据此验证每千次费用。

WA 每次领取在准入锁内写入一行。每任务最多一次模型调用或一次沙箱验证。同一候选已完成的 RUN 复用任务。RUN 需本人确认，任务过期后清理程序标为 UNCERTAIN，禁止重发或接受迟到结果。成功交付、任务终态和结算共同提交。内部 step 返回 usage（model、inputTokens、outputTokens、effective 和可选的 ollamaCloud），不向浏览器传递。缺失 Token 保留 NULL。按会话对回答和候选组合去重，拒答、未确认交付、空回复和 RUN 不计有效回答。模型和工具错误可在 reason 查看，包括 BUDGET、BUSY、INVALID、TIMEOUT、DENIED。故障时不能确认的费用为 NULL，未确认供应商时不输出金额。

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

## 教师评测

题目管理 → 教练盲评。独立合成包 fixed-v1，含故意注入的教学错误，不能用于学生辅导。[离线报告与导入](../../../agent/coach_eval/SINGLE_TURN.md)。

- GET /api/admin/coach/evaluations 初始化或复用本人各轮左右顺序。偏好提交前仅有轮次、上下文及回复。其他教师不能看到修正、身份或个人投票。
- POST /api/admin/coach/evaluations/{id} 使用共享会话与 CSRF，choice 取 LEFT、RIGHT、TIE、NEITHER、UNKNOWN，correction 最长 1000 字符。每人每轮只接受一次，重复提交返回 409，刷新核对。按原策略顺序保存，分歧按归一化偏好比较。原标签保留，人工偏好不自动晋升数据集。
- GET /api/admin/coach/evaluations/export 仅返回本人已评且服务端标为可导出的样本。三个接口均仅限教师，不读学生会话。
- 新库与已有库沿用 scripts/coach_service_database.py migrate、grant、verify，重复执行保留 oj_coach_review。更新演示内容时同步递增资源版本与样本键前缀，避免旧票错配。回退应用时保留该表和历史，不影响学生辅导。

## 题目页本地练习

GET /api/coach/practice/eligibility?problemKey=题号 仅接受学生身份。通过试点、题目可见性、竞赛与作业检查后，返回 Result 包装的 allowed=true、userId。拒绝或服务失败时页面不提供练习。页面打开时和随后每隔 30 秒刷新资格，已加载内容不具备即时撤回保证。此接口不授权执行或读取标程。学生另外点击运行自测时，题库自测服务照常检查身份与题目权限。练习不向模型发送材料，笔记只保存在本机。详见[本地演示](../../../front-end/tests/model-practice.md)。
