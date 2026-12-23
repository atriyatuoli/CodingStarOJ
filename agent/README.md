# CodingStarOJ Python Agent

For the independent STD-first task service on port 8011, see [M1 setup, API and replay](docs/problem-agent/M1.md).
For bounded tool calls, Judge configuration and the opt-in live tests, see [M2 exploration](docs/problem-agent/M2.md).
For the local Open-R1 pipeline, scoped context and SiliconFlow retrieval, see [M3 knowledge](docs/problem-agent/M3.md).

This service runs the LLM workflow for AI test input generation. The Java
backend calls it over HTTP and does not store the LLM API key.

For independent Windows build/start/stop/restart, JSON diagnostics, safe request logs,
and cross-service task tracing, see [application operations](../back-end/CodingStarOJ/docs/service-runtime.md).
`start-agent.ps1 -Action diagnose` reads protected runtime metadata without calling the model.

The project-owned knowledge corpus is stored under `knowledge/test-cases/`.
Set `RAG_ENABLED=true`, `MILVUS_URI`, and `MILVUS_TOKEN` in the local environment
to enable Milvus retrieval. Its built-in BM25 search does not require an
embedding API.

## Workflow

Each request goes through a closed-loop workflow:

0. When RAG is enabled, **Milvus retrieval** supplies bounded, cited reference
   material to all four roles using built-in BM25 and Chinese text analysis.
1. **Planner** assigns coverage targets and case categories.
2. **Generator** creates candidate input data.
3. Local deterministic validation and canonical-hash deduplication reject
   malformed, out-of-spec, or duplicate candidates.
4. An independent **Reviewer** checks every remaining candidate against the
   request requirements and the Planner's structured coverage criteria.
5. Missing or rejected categories enter at most two **Repair + Reviewer**
   rounds by default. Repair keeps the original coverage intent while filling
   only the remaining category counts.

The Python agent only returns reviewer-approved input candidates. It never
generates `expectedOutput`. The Java backend remains authoritative: it repeats
input-spec validation, executes active reference solutions in the judge
sandbox, checks solution agreement, and decides whether a candidate is ready
for review and publication.

## HTTP Contract

The Java backend sends one request to `POST /v1/test-cases/generate`. The
request contains `problem`, `generation`, and `existingSummary`. Hidden input
content never leaves Java; `existingSummary.inputHashes` is used only by the
local deterministic dedupe step and is absent from every model payload and
workflow audit record.

The response contains reviewer-approved `testCases` and `_meta.workflow`.
`_meta.retrieval` reports `DISABLED`, `HIT`, `EMPTY`, or `UNAVAILABLE` and bounded
source references. Retrieved text and search queries never enter the audit.
`workflow.status` is `COMPLETED` only when the requested count is reached without a
call-limit or workflow failure. Known validation failures or exhausted call budgets may
return previously approved candidates as `PARTIAL`. A timeout, disconnect or provider
5xx fails the request instead: it never releases partial candidates or automatically
replays a possibly billed call. `expectedOutput` is forbidden in every model response.

In discovery mode, Java supplies the task, claim attempt, request UUID and deadline
in `X-AI-*` headers; Python validates them before acceptance and echoes them in the
response. Every workflow shares the remaining invocation time, including streamed body
reads. Provider concurrency is coordinated across replicas using Redis permits that
remain reserved for uncertain calls until an operator confirms provider completion.
See [deadlines, quota setup and manual retry](../back-end/CodingStarOJ/docs/ai-budget-and-retry.md).

`_meta.workflow.attempts` is a bounded categorical audit array. Its length
must equal `modelCalls`, and each item has this shape:

```json
{
  "stage": "planner|generator|reviewer|repair",
  "kind": "PRIMARY|RETRY|STRUCTURED_FALLBACK",
  "outcome": "HTTP_2XX|HTTP_429|HTTP_5XX|HTTP_ERROR|TIMEOUT|NETWORK_ERROR|RESPONSE_TOO_LARGE|REQUEST_ERROR|REQUEST_ENCODING_ERROR|SCHEMA_ERROR",
  "httpStatus": 200
}
```

`httpStatus` is required only for `HTTP_*` outcomes and is `null` for timeout,
transport, request, and schema failures. Prompts, input hashes, response
bodies, and raw exception messages are never written to this audit.

The optional structured `InputSpec` is bounded before it is sent to a model:

- at most 64 line rules, 64 token rules per line, and 512 token rules total;
- at most 64 semantic rules and 64 extracted assumptions, each at most 500 characters;
- `maxBytes` and `maxTotalTokens` are non-negative Java `int` values;
- token `min` and `max` are signed Java `long` values.

The Java backend repeats these limits and the deterministic L1/L2 checks before
any reference solution is executed.

## Student coach

`POST /v1/coach/step` accepts a private request from the coach service using
`X-Agent-Token` and the existing invocation headers with a `coach_` task ID.
`DIAGNOSE` and `HINT` return a short question about an area of the submitted
code. `EXAMPLE` returns a candidate input for the student to inspect and run.
`EXPLAIN` needs the candidate and both observed outputs, including an empty
string when the program produced no output.

The stateless LangGraph checks the observed output, then routes each turn to
a diagnostic question, example with an observation objective, explanation,
or an inconclusive result. Agreement after judge output normalization needs no model call.
When the model cannot select a supported example, the student gets a
manual tracing suggestion and a null candidate. The graph checks the topic
and optional source line and renders the student-facing message locally.
Examples support empty stdin, numbers, short strings and grids over `abcxyzACGTXYZ01.#`,
and alphabetic tokens copied from the public sample input.
Each candidate fits within 16 lines and 1024 bytes. Each step uses at most one
model call, 512 output tokens (1536 for Ollama Cloud) and 30 seconds within the caller's deadline.
`AGENT_COACH_MAX_CONCURRENT_REQUESTS` defaults to one per process. The
existing provider quota continues to bound all workflows. Session history
and consent are managed by the coach service. LangSmith tracing is disabled
for coach turns.

To use an existing Ollama subscription, set `AGENT_COACH_OLLAMA_CLOUD=true`,
`LLM_BASE_URL=https://ollama.com/v1`, `LLM_API_KEY` and `LLM_MODEL` in the
private Agent environment. This sends authorized context to Ollama Cloud.
Update `COACH_PROVIDER_DISCLOSURE` and obtain fresh consent before enabling
student traffic. Subscription usage is outside the local yuan budget.

Run the offline HTTP contract tests from `agent/` with
`python -m unittest discover -s tests -p test_coach_http.py`.

## Configuration

Copy `.env.example` to `.env`, replace the placeholders with local values, and
keep `.env` untracked. `start-agent.ps1` loads it into the process environment;
when running Python directly, export the variables before starting the service.

| Variable | Purpose | Default |
| --- | --- | --- |
| `AGENT_HOST` | HTTP listen address | `127.0.0.1` |
| `AGENT_PORT` | HTTP listen port | `8001` |
| `AGENT_API_TOKEN` | Shared token used by the Java backend | empty |
| `AGENT_MAX_CONCURRENT_REQUESTS` | Per-process cap for concurrent workflow/model calls | `4` |
| `LLM_QUOTA_REDIS_URL` | Private shared Redis URL; required in discovery mode | empty |
| `LLM_QUOTA_SCOPE` | Same Redis key for every replica using one provider account | `codingstar:ai:provider:default` |
| `LLM_PROVIDER_MAX_CONCURRENT` | Shared provider permit limit; initialize only after confirming idle | `4` |
| `AGENT_MAX_CANDIDATE_INPUT_BYTES` | Per-candidate deterministic byte limit | `65536` |
| `LLM_BASE_URL` | OpenAI-compatible API base URL | empty |
| `LLM_API_KEY` | LLM provider API key | empty |
| `LLM_MODEL` | Model name | `gpt-5.1` |
| `LLM_TIMEOUT_SECONDS` | Timeout for one model request | `60` |
| `LLM_PROBLEM_STAGE_TIMEOUT_SECONDS` | Per-request timeout used only by the XCPC problem workflow | `120` |
| `LLM_WORKFLOW_TIMEOUT_SECONDS` | Deadline for the complete workflow | `720` |
| `LLM_WORKFLOW_MAX_ROUNDS` | Maximum Repair + Reviewer rounds | `2` |
| `LLM_WORKFLOW_MAX_PARALLEL_STAGES` | Maximum independent problem-generation roles executed in parallel | `4` |
| `LLM_WORKFLOW_MAX_VALIDATION_RETRIES` | Bounded corrective retry after a locally invalid structured artifact | `1` |
| `LLM_MAX_TRANSPORT_RETRIES` | Bounded retry for transient LLM network/5xx/429 failures | `2` |
| `LLM_MAX_RESPONSE_BYTES` | Maximum model response size | `1048576` |
| `LLM_STRUCTURED_OUTPUT` | Request provider structured output | `true` |
| `LLM_PROBLEM_REASONING_EFFORT` | Send `reasoning_effort` for problem generation and repair. Leave empty unless the provider supports the selected value. | empty |
| `LLM_TEMPERATURE` | Model sampling temperature | `0.3` |

## Run

Start the Agent from the `agent` directory so it loads the local `.env`:

```powershell
cd agent
Copy-Item .env.example .env
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install --require-hashes -r requirements.lock
# Edit .env with your endpoint, model, and private tokens before starting.
.\start-agent.ps1
```

Set `AI_AGENT_TOKEN` in Java to the same private value as `AGENT_API_TOKEN`. See the
[repository README](../README.md) for backend build and startup commands.

### Nacos discovery and process ownership

The official [nacos-sdk-python](https://github.com/nacos-group/nacos-sdk-python) Naming SDK
is pinned to **3.2.0**, verified with Nacos **3.2.4**. `requirements.lock` pins transitive
dependencies and hashes for Windows and Linux. Regenerate it deliberately with
`uv pip compile pyproject.toml --universal --generate-hashes --output-file requirements.lock`.

Enable `NACOS_ENABLED=true` in Python and Java, with matching `NACOS_SERVER_ADDR`,
`NACOS_NAMESPACE` (namespace ID), `NACOS_GROUP`, application credentials and
`AI_AGENT_SERVICE_ID=oj-agent`. Allow the Nacos HTTP port and gRPC port (8848/9848
by default). `AGENT_HOST` controls the listen interface; `AGENT_ADVERTISED_IP`
(or `SERVICE_IP`) must be a literal IP reachable **from Java**. Use `127.0.0.1`
only when Java and Python run on the same host. Never advertise `0.0.0.0`.

Java's `AI_AGENT_DISCOVERY_ENABLED` defaults to `NACOS_ENABLED`. Each HTTP call
selects one instance using Spring Cloud LoadBalancer. Discovery failure fails
closed; it never uses `AI_AGENT_BASE_URL` or automatically retries a generation POST.
For standalone debugging explicitly disable discovery on both sides and configure
`AI_AGENT_BASE_URL=http://127.0.0.1:8001` in Java.

The SDK event loop remains alive for the entire HTTP service lifetime. Registration
follows listener initialization; requests stay unavailable until registration succeeds.
Registration timeout is `NACOS_STARTUP_TIMEOUT_SECONDS` (default 20 seconds).
Connection health can make readiness unavailable without invoking the model.
The SDK maintains the ephemeral connection and reconnects; Nacos does not supervise
or restart the Python process and registration does not prove model availability.

On Windows, use the same private `-EnvFile` for one managed instance:

```powershell
.\start-agent.ps1 -Action start
.\start-agent.ps1 -Action status
.\start-agent.ps1 -Action restart
.\start-agent.ps1 -Action stop
# Additional instance: separate .env file, port and private process/log directory.
.\start-agent.ps1 -Action start -EnvFile C:\private\agent-second.env
```

The script checks ports, records PID plus process start time, and keeps logs and
a local stop signal under ignored `.runtime/agent-<port>/`. `stop` refuses a reused
or unrelated PID. A private per-process stop file supports graceful background
shutdown on Windows without a public management HTTP endpoint. Foreground Ctrl+C,
Windows Ctrl+Break and Docker SIGTERM also initiate shutdown. Stop rejects new
generation/model probes, deregisters, waits up to `AGENT_SHUTDOWN_GRACE_SECONDS`
(default 30 seconds), then closes SDK/listener. Requests exceeding that deadline
may have uncertain results; do not automatically replay paid work. Existing task
recovery/total-budget improvements are separate migration tickets.
If model workers remain blocked at the deadline, the process exits with code **2**
after SDK/listener cleanup, bypassing Python's unbounded executor exit join. This
is an uncertain interrupted operation, not successful generation; inspect its
business task before any manual retry. A fully drained normal stop exits with code 0.

### Docker

Build from the repository root:

```powershell
docker build -f agent/Dockerfile -t codingstar-agent:local .
docker run -d --name codingstar-agent --env-file C:\private\agent-docker.env --stop-timeout 45 -p 8001:8001 codingstar-agent:local
```

Set `AGENT_HOST=0.0.0.0` and advertise the container IP when Java shares its network,
or the Docker host IP with the **same published/internal port**, so the registered
port is Java-reachable. Run as UID 10001; SDK logs/cache use writable `.runtime/nacos/`.
Allow at least drain grace + 15 seconds before Docker forcibly stops the process.
Image installation verifies locked package hashes. No private `.env` belongs in the image.
Normal startup never synchronizes knowledge, even with the legacy `RAG_SYNC_ON_START=true`.
Use one explicit, Redis-serialized operator command. Replica count does not increase provider quotas;
keep Java and Python concurrency limits within the same provider budget.

To import or query the bundled knowledge with the configured Milvus service,
run from the `agent` directory:

```powershell
.\start-agent.ps1 -Action knowledge-manifest
.\start-agent.ps1 -Action sync-knowledge -ConfirmKnowledgeSync
.\start-agent.ps1 -Action search-knowledge -Query '整数溢出和边界值'
.\start-agent.ps1 -Action knowledge-sync-status
```

The default endpoint is `http://127.0.0.1:8001/v1/test-cases/generate`.
`GET /health` is process liveness; `GET /ready` is cheap application/registration
readiness (503 while starting, disconnected or draining). Neither calls a model.
Java `GET /api/admin/problem-generations/health` checks Agent/sandbox readiness without a model call.
The teacher explicitly uses `POST /api/admin/problem-generations/probe` for a real model capability check.
It forwards to token-protected `GET /v1/ai/health`, rate-limited across replicas by provider Redis scope
(`LLM_HEALTH_MIN_INTERVAL_SECONDS=60`). Repeated probes return 429; coordination failure fails closed.
Search/manifest commands output safe references, not retrieved text. See
[knowledge provenance and operator recovery](../back-end/CodingStarOJ/docs/knowledge-provenance.md)
for source versions, persistent Milvus storage, synchronization locks, degraded reads and recovery.

## Test

```powershell
cd agent
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
```


## 按教师任务编号排查模型调用

工作台的范围、前置依赖和验收步骤见[生题工作台任务草稿](docs/ai-generation/README.md)。

整题生成的题面、样例修订和题面修复使用模型内部的输入布局 V3。模型只描述每行的 repeat、tokens、arrayLengthFrom。普通行和重复查询行的 arrayLengthFrom 为 null。若首行是 n q，第二行包含 n 个整数，则第二行只声明一个整数规则并设置 `"arrayLengthFrom":"1:1"`，行号和列号从 1 开始。长度只能引用前面固定行中的整数标量。重复行数量与 q 的关系仍由语义约束和校验程序检查。

Agent 将模型结果转换成 InputSpec V2，再校验输入范围、数组长度和样例。旧模型 V2 回答仅在重复行上忽略没有被引用的普通整数标签。外部接口、断点产物和 Java 校验仍使用原协议。新提示词和输出结构改变了阶段摘要，旧题面断点不能直接复用。模型侧数组位置不合法会记录 INVALID_DRAFT_LAYOUT。

阶段事件与重连说明见[跨服务契约](../back-end/CodingStarOJ/docs/ai-budget-and-retry.md)。受理中的生题与修复请求通过内部 GET /v1/problems/progress 提供开始和结束事件。查询需要原调用身份与 Agent 令牌，任务返回后内存快照释放。教师只通过题库服务的详情和 SSE 读取脱敏记录。

教师可以从出题失败提示复制任务编号。维护人员在 agent 目录运行以下命令，把 apg_demo 换成实际编号。

新版题库按[教师初审与沙箱后审核协议](../back-end/CodingStarOJ/docs/ai-budget-and-retry.md)使用 `X-AI-Review: sandbox-v1`。认证的整题生成请求默认只生成初审候选，禁止提前派发 test_plan。新草稿和题面修订使用简体中文。Agent 将题目描述、输入格式、输出格式和数据范围组装为 Markdown 题面，数学公式使用 KaTeX 语法。公开样例单独展示。模型仅为公开样例提供输入，题库在 Docker 中运行标程并用独立解复核，结果一致才写入样例输出并进入初审。题库验证教师审批后发送 `_phase=tests` 与 `_approved`，只生成测试计划。测试数据阶段重试可附加 `_testRetry`，仅允许 GENERATOR_INVALID 或 GENERATOR_DUPLICATE，复用已确认的题面与输入规格并提醒模型避开上次的错误。五项程序检查通过后，题库直接进入教师终审，不再主动调用模型审核接口。检查摘要、候选题包与审核意见仅供内部工作流使用。[回归说明](docs/ai-generation/sandbox-review.md)列出了分阶段验收入口。

题面修订阶段可用 `repeatCountFrom` 指向前面固定行的整数计数字段（行列均从 1 开始）。例如第一行的第二个数 m 表示边数，对应 `1:2`。当 m 最小值为 0，边块在 V2 中转换为 `*`，最小值为正则转换为 `n`。数组长度仍用 `arrayLengthFrom`。实际行数与 m 是否相等由可执行校验器检查。

### 教师草稿的上下文与输出校验

教师页面选择 EASY 时，默认以 A+B 为入门基准。普通语法练习限单组 1 至 3 个小整数，声明范围为 −10000 到 10000 以内。草稿和修订阶段检查结构、上下界及超出入门范围的题型。若题目方向明确指定数组、循环、排序等专题，则提示模型只考该专题的基础操作。题目方向和难度指令参与断点匹配。程序实际复杂度与教学适用性仍由教师初审。

标程、独立解和输入校验器可以并行生成。两份解法通过语言、角色和源码差异检查后，正确性证据阶段才会收到每份程序的角色、语言和最多 1,200 个字符的说明。说明来自已生成的程序记录，不能证明源码实现正确。该阶段不接收源码、私有断点或隐藏数据。模型提供数学不变量、适用范围和局限，平台根据实际程序清单生成对拍方案。方案不代表已经运行通过。改变程序内容会使证据断点失效，独立解仍看不到主标程。

即使提供方未启用严格结构化输出，模型仍会收到 JSON Schema。题面阶段和教师流程中的生成或修复阶段允许一种本地纠错。仅当单个完整 JSON 对象后只多出一个右花括号，且响应未标记截断时，才忽略该结束符。仍需通过原有字段、类型及业务校验。成功恢复写入 `agent.json.recovered`，原始返回依旧按既有私有记录设置保存。多个对象、重复键、缺失括号和额外文字不能通过此方式恢复。

时间线出现 `MISSING_REPAIR_INPUT_SPEC` 表示修复题面时遗漏了输入规格。出现 `MISSING_EXECUTABLE_EVIDENCE` 表示缺少可复核的检查。正确性证据需覆盖独立论证和可复现检查，允许分条说明。多份解法的输出一致只能作为检查，不能代替独立论证。

当联合修复只缺可复核检查时，Agent 先检查其他修改，合格后在当前请求内保留这些字段。剩余预算允许时只请求替换 correctnessEvidence，再按原目标验证完整补丁并重新审核。保留字段不会写入恢复断点。系统不会自动修改证据标志或在失败时使用旧证据发布。

时间线出现 `MISSING_REPAIR_INPUT_SPEC` 表示修复题面时遗漏了输入规格。出现 `MISSING_EXECUTABLE_EVIDENCE` 表示缺少可复核的检查。正确性证据需覆盖独立论证和可复现检查，允许分条说明。多份解法的输出一致只能作为检查，不能代替独立论证。

当联合修复只缺可复核检查时，Agent 先检查其他修改，合格后在当前请求内保留这些字段。剩余预算允许时只请求替换 correctnessEvidence，再按原目标验证完整补丁并重新审核。保留字段不会写入恢复断点。系统不会自动修改证据标志或在失败时使用旧证据发布。

```powershell
.\.venv\Scripts\python.exe -m codingstar_agent.generation_trace apg_demo
.\.venv\Scripts\python.exe -m codingstar_agent.generation_trace apg_demo --usage
```

加上 `--usage` 后按整题和阶段汇总用量。先检查 `cacheReportedCalls` 与 `calls`，再看 `cacheHitPercent`。命中率只用已回传命中数的请求计算，分母为这些请求的输入 token 总和。旧日志、超时和未报告字段会导致统计不完整。没有可计算的命中率时返回 null。每次重试独立计数，复用断点不计入调用。并发阶段的 `transportMs` 是各次耗时之和。

支持 `usage.prompt_cache_hit_tokens` 与 `usage.prompt_tokens_details.cached_tokens`。费用仅累加上游明确返回的数字 `usage.cost`，单位沿用该提供方，覆盖次数见 `providerCostReportedCalls`。不同计费单位不能直接相加。更多验证说明见[任务 11](docs/ai-generation/11.md)。

命令逐行读取本机 .runtime/agent-8001 下各进程的 *.err.log。其他实例可用 --directory 指定目录。输出为经过字段和分类筛选的 JSON 行，按文件修改时间及文件内顺序排列。找不到任务返回 1，参数错误或日志不可读返回 2。不会读取原始回答库或发出模型请求。损坏行会跳过，日志缺失不能证明未调用。

新版本对带 apg_ 身份的 agent.model.validation 记录 rule，无需开启回答采集。用 modelRequest 关联 agent.model.timing，用 aiRequest 和 attempt 区分派发。旧日志不会自动补录。location 中的数组下标从 0 开始，line 从 1 开始。例如 problem.samples[1].inputData、line=2、expectedTokens=5、actualTokens=1 表示第二个样例第二行应有 5 项，实际 1 项。重复行可能有多种匹配方式，仅在固定前缀可确定位置时输出行号与数量。

| 分类 | 排查方向 |
|---|---|
| TOKEN_COUNT、TOKEN_VALUE、LINE_COUNT | 核对输入规格与样例或测试输入 |
| EMPTY_RESPONSE、INVALID_ENVELOPE | 检查上游是否返回有效的消息正文 |
| OUTPUT_TRUNCATED | 上游明确报告达到长度上限且响应解析失败 |
| INVALID_JSON、INVALID_SCHEMA | 分别检查 JSON 语法及字段或业务约束 |
| DUPLICATE_INPUT | 测试输入与样例或其他测试发生重复 |

如需检查原始运行日志，在仓库根目录的 PowerShell 查询，将变量换成页面上的实际编号。

```powershell
$taskNumber = 'apg_实际编号'
Get-ChildItem agent/.runtime -Recurse -Filter '*.err.log' | Select-String -SimpleMatch $taskNumber
```

Java 记录任务状态。Agent 的 JSON 日志用 `task` 关联同一任务，用 `attempt` 和 `aiRequest` 区分不同调用。阶段事件带 UTC 时间和阶段名；并行阶段的记录可能交错。`agent.stage.started` 表示进入阶段，`completed` 或 `failed` 记录阶段耗时。单个阶段失败后工作流可能修复并继续，最终结果以请求摘要和 Java 任务状态为准。

`agent.model.attempt` 中的 `httpStatus` 是模型服务返回的 HTTP 状态。若返回 200 后出现 `agent.model.validation` 的 `SCHEMA_ERROR`，说明本地解析或校验失败。若返回 503 且结果为 `HTTP_5XX`，说明提供方返回服务错误。`agent.request` 的 `status` 是 Agent 对 Java 的响应。日志只记录阶段、分类和关联字段；计费情况需要核对提供方记录。历史请求保留原有粒度。


### 生成故障回放

使用已安装 Agent 锁定依赖的 Python。夹具自动启动回环端口上的真实 Agent 和本地模型服务，直接构造测试配置，无需加载开发环境的模型密钥。

- `python -m unittest discover -s tests -p test_problem_generation_http.py` 在 agent 目录运行，下面两条命令在仓库根目录运行。
- `python agent/tests/problem_replay.py` 运行 Java 21 / Maven、隔离 H2、教师 HTTP 接口和异步 worker。持续返回重复输入会触发有限次数的校验重试，上游 503 至多发送一次。两个任务均保存可供刷新查询的诊断。
- `python agent/tests/problem_replay.py --sandbox` 增加一条成功路径。提供本次测试专用的回环判题节点端口 `CODINGSTAR_REPLAY_JUDGE_PORT` 及其令牌 `CODINGSTAR_REPLAY_JUDGE_TOKEN`。测试让 Docker 编译校验器及两种语言的参考程序，断言八组隐藏数据落库，题目保持私有并进入教师审核。
- CI 的 `generation-replay` 和 `generation-page` 在日常变更运行。手动运行 CI 可额外启动 `generation-sandbox`，在临时托管机器上建立独立节点。

任务查询到 `AI:test_plan:DUPLICATE_INPUT` 表示测试输入重复，`AI:test_plan:PROVIDER_5XX` 表示模型服务在同一步骤返回服务器错误。两者沿用原有防重复计费策略。Agent 的 `agent.model.sending` 及 `agent.model.timing` 通过 `modelRequest` 关联同一物理调用，`capacityWaitMs` 是本地及共享配额的等待时间，`transportMs` 含网络往返和读取响应的时间。Java 的 `ai.task.failure` 记录异常类型和调用位置，便于排查进入沙箱后的错误。

### 查看出题模型的原始回答

多程序核对出现 `REF_` 失败码时可根据语言、角色和评测范围定位程序。定向修复只向模型提供对应的一份实现，返回后在本地合并并校验完整题包。字段与边界见[质量检查进度](../back-end/CodingStarOJ/docs/ai-budget-and-retry.md#质量检查进度)。

在本机 Agent 的环境文件设置 `PROBLEM_ANSWER_LOG_DIR=~/.codingstaroj/problem-answers` 并重启后生效。选择仅维护人员可读的目录。留空关闭采集。SQLite 文件包含未发布题面、测试数据和标程，应使用运行 Agent 的系统账号查看。

在 agent 目录运行 `python -m codingstar_agent.answer_trace <任务编号>` 列出保留的调用，再用 `--request <modelRequest>` 查看对应回答。自定义目录使用 `--directory <目录>`。只读查询不会发起重试。

仅采集携带出题任务身份且 HTTP 成功返回的 assistant 正文，保留最近 128 条。包括格式非法但仍可提取的文本，已知的模型及 Agent 密钥会被遮盖。超时、上游错误或没有可提取文本时只能检查阶段日志。公共请求日志只写关联编号和状态；磁盘写入失败记录 `agent.answer.write_failed`。关闭开关后已保存的文件仍保留。

教师生题和定向修复遇到上游超时、断线或 5xx 时停止该调用，不自动重发。只在教师核对计费风险后创建重试任务。整题生成可从题库服务提供的私有断点恢复，命中阶段输出 agent.stage.reused，未命中或失效的内容阶段重新执行。审核与沙箱仍须通过。带断点的人工恢复对内容阶段禁用额外格式纠错轮次。健康探测和明确拒绝的 429、结构化格式降级沿用独立策略。

### 大数组测试输入

题库通过 X-AI-Generator 请求头协商 cpp17-v1。输入规格的字节上限大于 65536、总 token 上限大于 4096，或长度变量最大值大于 4096 时，模型只返回 C++17 生成器和每组参数。Agent 校验字段与覆盖范围，题库调用执行沙箱并校验产生的输入。生成器不提供答案，失败不会降级成截断输入。

未协商生成器或未达到上述条件时沿用以下规则。

当 V2 输入只含两行，第一行声明长度，第二行是引用该长度的整数数组，且可构造至少 128 项时，测试计划采用等差段。每段仅含 start、step 和 count，按顺序拼接并由 Agent 写入实际长度。每组最多 12 段、4096 项，同时遵守题目规格、单组 65536 字节和整批 256 KiB 的上限。超限会拒绝，不会截掉数组尾部。这个限制只约束生成的测试数据，不改变题目声明的合法输入范围。

示例中两段分别从 0 开始递增 2 取 4 项、从 5 开始递减 2 取 3 项，得到长度为 7 的数组 0 2 4 6 5 3 1。Agent 展开后执行数量、规格、去重和分类校验。审核时可无损还原的长数组会重新表示为等差段。Java 收到的仍是完整输入字符串，继续执行 Validator 和双标程校验。若上游明确返回长度截断且响应无法通过校验，test_plan 和 repair 不再自动重复发送。

在 agent 目录使用 `python -m unittest discover -s tests -p test_problem_generation.py -k large_array_plan` 和 `python -m unittest discover -s tests -p test_problem_generation_http.py -k exhausted_validation` 分别验证大数组和截断处理。

在 agent 目录运行 `python -m unittest discover -s tests -p test_problem_generation_http.py`，使用回环提供方验证重启、摘要失效、预算和中断。运行 `python tests/problem_replay.py` 联调题库服务和真实 Agent。协议与部署顺序见[断点恢复](../back-end/CodingStarOJ/docs/ai-budget-and-retry.md#整题阶段断点)。
