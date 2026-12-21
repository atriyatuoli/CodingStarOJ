# 学生解题教练

学生从本人的普通练习 WA 提交进入辅导，勾选授权后开始分析。源码和公开题面会发送给服务端配置的模型。学校应在启用试点前告知学生所选供应商、处理地点及其数据政策。平台保留辅导记录七天，学生可提前撤回并删除；本地删除范围是平台保存的辅导记录，模型供应商的处理取决于部署条款。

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

## 教师评测

题目管理 → 教练盲评。独立合成包 fixed-v1，含故意注入的教学错误，不能用于学生辅导。[离线报告与导入](../../../agent/coach_eval/SINGLE_TURN.md)。

- GET /api/admin/coach/evaluations 初始化或复用本人各轮左右顺序。偏好提交前仅有轮次、上下文及回复。其他教师不能看到修正、身份或个人投票。
- POST /api/admin/coach/evaluations/{id} 使用共享会话与 CSRF，choice 取 LEFT、RIGHT、TIE、NEITHER、UNKNOWN，correction 最长 1000 字符。每人每轮只接受一次，重复提交返回 409，刷新核对。按原策略顺序保存，分歧按归一化偏好比较。原标签保留，人工偏好不自动晋升数据集。
- GET /api/admin/coach/evaluations/export 仅返回本人已评且服务端标为可导出的样本。三个接口均仅限教师，不读学生会话。
- 新库与已有库沿用 scripts/coach_service_database.py migrate、grant、verify，重复执行保留 oj_coach_review。更新演示内容时同步递增资源版本与样本键前缀，避免旧票错配。回退应用时保留该表和历史，不影响学生辅导。
