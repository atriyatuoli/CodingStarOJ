# 学生解题教练

学生从本人的普通练习 WA 提交进入辅导，勾选授权后开始分析。源码和公开题面会发送给服务端配置的模型。学校应在启用试点前告知学生所选供应商、处理地点及其数据政策。平台保留辅导记录七天，学生可提前撤回并删除；本地删除范围是平台保存的辅导记录，模型供应商的处理取决于部署条款。

## 学生直接提问

学生可从题目页或导航进入 /coach，输入题号并预览题面。新会话首次发送前确认处理政策。勾选引用只对当前轮生效。学生可以添加自己的同题、普通、已完成练习提交，或粘贴代码片段，不会执行程序。题面与提交源码由所属服务实时读取，教练表只保存提交编号及题面引用标记。学生输入的问题和片段也属于会话内容。自创建起七天到期，删除级联清理问答。用于限流的独立计数只保留用户编号和时间，一天后清理。

- GET /api/coach/practice/eligibility?problemKey=… 成功返回 allowed 和 userId。内部题库 GET /internal/coach/problems/topic?problemKey=… 按题号校验公开和竞赛条件，返回数值 problemId 与 statement。提交内部接口只有 oj-coach 可选 reference=true 引用非 WA 练习。
- /api/coach/chat 下 GET /preview?problemKey=… 可选 submissionId，返回 statement、providerDisclosure、sourceCode。根路径 GET 列出本人未过期会话的编号、题号及到期时间，便于限制期撤回。根路径 POST 提交 problemKey、consent 和 providerDisclosure。
- /{id} 支持 GET、DELETE 和 POST。每轮 POST 使用 requestId、question、statement 布尔值及可空的 submissionId、snippet。重复键且载荷一致时只确认已有轮次。/{id}/events 提供短连接 SSE 状态流。刷新通过 GET 恢复，排队或运行超过五分钟标记失败，不自动重发。与 WA 分开计算并发、每日次数和会话次数，各沿用相同配置数值，聊天每段最多 64 轮。
- 内部 POST /v1/coach/chat 沿用 Agent 鉴权、截止时间和关联头。只接受 question、statement、sourceCode、snippet 和 history。早期问题保留首尾、思路、目标、来源和已给提示，最近三轮保留全文。返回 message、idea、goal、mode。默认本地按常见思路提供引导，无法判断任意代码正确性。显式配置 AGENT_COACH_LOCAL_FREE=true 且服务为已确认免费、不转发的本机兼容端点时，每轮最多请求一次分类，模型输出仅用于选择预设教学内容。预算不足或选择无效时回到本地提示。外部付费端点关闭。
- 上线前按下文顺序迁移、授权并校验新增的 oj_coach_chat、oj_coach_turn、oj_coach_chat_usage，旧库可重复执行。回退前先停用聊天入口，等待执行结束并保留清理程序至最后一条记录过期，再按先子后父顺序处理空表及新增权限。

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

- 准备两个学生账号、一名教师、一份公开练习题及一条本人 WA 提交。确认学生可以从提交页授权；另一名学生访问同一 URL 时无法取得辅导内容。
- 依次获取诊断、申请自测例子，确认点击运行之前没有沙箱调用。保留学生实际输出与可信预期作为两种不同数据；缺少合法性或固定版本依据时界面只展示自测结果。
- 运行中给该学生登记同题作业，检查结果交付和历史查询；另一名学生不受该作业影响。作业截止但同题仍有生效竞赛限制时，继续关闭。
- 刷新页面应恢复可访问的会话。撤回并删除后，旧会话链接失效，原提交仍可查询；停用教练时正式提交仍可使用。
- 观察核验成功的反例数与自测运行数、各阶段耗时、配额拒绝和普通判题延迟。由试点教师收集学生是否能解释错误原因的反馈，单次通过率不能代替教学评价。
