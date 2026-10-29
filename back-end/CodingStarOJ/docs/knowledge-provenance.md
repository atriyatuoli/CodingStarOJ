# 知识来源、同步与探测

知识资料由项目在 `agent/knowledge/test-cases/` 中维护并随 Git 版本管理。这里仅存放人工整理的通用测试设计规则；学生源码、题目隐藏输入、预期输出和业务任务不写入知识库。Milvus 是检索索引，正式测试点、候选和任务仍归 Java 题库服务管理。

## 来源与审计

`knowledge-manifest` 列出本地知识的公开相对文件名、标题、片段 ID 与内容修订号。ID 由相对文件名和片段位置产生，`revision` 是片段标题与完整内容的 SHA-256 前 16 位；内容修改形成新修订，同步不会改写已有生成记录中的历史摘要。审计协议 `milvus-bm25-v1` 表示索引契约版本，不代表材料版本；追溯材料需要同时保存 `source`、`id`、`revision`，并保留对应 Git 历史。

目前测试输入生成使用这套检索，整题生成尚未接入 RAG。生成响应及 Java 审计仅保留状态、耗时、上下文字符数与受限来源字段（ID、标题、相对路径、修订号、分数）。不保存检索全文、查询、隐藏输入或凭据。即使没有形成候选，任务所属教师仍可查询已有检索摘要；学生和其他教师无权读取该任务。历史未记录摘要的任务显示摘要缺失，不推断为命中。

| 状态 | 含义 |
| --- | --- |
| `HIT` | 有经过校验、分数为正的来源，已供覆盖规划参考 |
| `EMPTY` | Milvus 查询成功，但没有相关来源 |
| `UNAVAILABLE` | 检索超时、依赖不可用、同步未完成或响应不合法，已按原验证链降级 |
| `DISABLED` | 本次未启用检索 |

这些状态均不代替 Java 的输入校验、权威标程执行、候选验证和教师审核。检索材料按不可信参考处理。模型阶段失败时，Python 的完整错误响应可携带已知的受限检索摘要；Java 核验调用关联、字段与期限后单独保存摘要，仍保留 `UNCERTAIN`，不创建候选或重放模型请求。没有收到可信响应时不推断检索结果。读取总时间和完整响应体均有界，Milvus 令牌不随代理或重定向发送。

## 独立同步

正常 Agent 启动、重启、扩容和就绪巡检均不创建、更新或删除索引。旧的 `RAG_SYNC_ON_START=true` 也被忽略。运维从一个受控终端加载私有配置，先审阅材料，再显式更新知识集合：

```powershell
# 从 agent/ 执行。凭据从本机 .env 载入，不放进参数或 Git。
.\start-agent.ps1 -Action knowledge-manifest
.\start-agent.ps1 -Action sync-knowledge -ConfirmKnowledgeSync
.\start-agent.ps1 -Action search-knowledge -Query '整数溢出和边界值'
.\start-agent.ps1 -Action knowledge-sync-status
```

同步使用现有共享 Redis 地址 `LLM_QUOTA_REDIS_URL`，所有读写方必须使用相同 Redis 库、Milvus URI 与集合名。知识同步锁按 Milvus URI 和集合单独派生，与提供方模型配额分开。一次只允许一个受控同步，检查集合归属后 upsert 当前材料并删除该集合中不再存在的片段，最后 flush。每次操作前核验锁归属；查询方在锁存在时直接返回 `UNAVAILABLE`，并在查询前后核对同步状态与递增版本。查询期间即使完整完成了一轮同步，也会丢弃本次结果并降级，避免使用正在变化的索引。Redis 不可用时拒绝同步并让检索降级。

锁与“同步未完成”标记不自动过期。同步失败、进程崩溃或写入响应不确定时保留锁；先停止原同步进程，并核对 Milvus 的相关操作均已结束，才可使用 `knowledge-sync-status` 中的 token 定向解锁。解锁保留未完成标记，检索继续降级，直到下一次完整同步与 flush 成功才原子清除标记并恢复读取：

```powershell
.\start-agent.ps1 -Action unlock-knowledge-sync -SyncLockToken <token> -ConfirmSyncStopped
# 解除锁后重新执行一次完整同步，核对 manifest 和检索结果。
.\start-agent.ps1 -Action sync-knowledge -ConfirmKnowledgeSync
```

确认参数表达运维已完成核对，工具不能代替核对远端操作。恢复 Redis 状态前须停止所有同步写入，不能清空或恢复锁后让旧写入者继续运行。Redis 应启用持久化；Milvus 持久卷应覆盖其 `/var/lib/milvus`（按所部署镜像确认），与容器生命周期分开，并备份材料与索引数据。禁止用 `docker compose down -v` 当作普通重启；需要更换索引时先备份并单独审阅操作，不随副本启动重建。

当前 `MilvusKnowledgeBase.sync` 是受信任运维工具使用的底层索引适配器；正常操作必须使用上述受控命令。不要把同步方法暴露为生成 API。同步凭据仅放在私有环境，运行账号可进一步按部署方式限制为只读检索权限。

## 轻量就绪与真实模型能力

| 接口 | 行为 |
| --- | --- |
| Python `GET /health` | 仅进程存活，无模型与索引操作 |
| Python `GET /ready` | 应用与注册状态，断开或下线时返回 503，不验证模型或 Milvus 可用性 |
| Java `GET /api/admin/problem-generations/health` | 教师授权的 Agent/判题沙箱就绪摘要，不请求模型；UP 不表示模型已验证 |
| Java `POST /api/admin/problem-generations/probe` | 教师明确触发、受 Cookie/CSRF 保护的真实模型能力检查；可能产生费用 |
| Python `GET /v1/ai/health` | `X-Agent-Token` 保护的内部能力接口，受共享限频和提供方并发约束 |

模型能力检查使用 `LLM_HEALTH_MIN_INTERVAL_SECONDS`（默认 60 秒）限制同一提供方 Redis scope 的副本总频率，失败也消耗该窗口；重复请求返回 429，不发模型请求。共享限频不可用时返回 503，不能回退为各副本无限探测。Java 保留 429，前端只在教师点击时调用 POST，页面加载和轮询不调用该接口。独立直连调试未配置 Redis 时仅有进程内限频；Nacos 模式强制配置共享 Redis。一次能力检查仍可能按既有有限策略重试，其语义不保证提供方只计费一次。

模型 Key、Agent 令牌、Milvus 与 Nacos 凭据分别从私有环境加载。公开模板只有占位值；注册元数据和业务审计不存放凭据，异常日志不输出提供方原始响应或检索内容。
