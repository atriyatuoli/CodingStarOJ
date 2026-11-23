# CodingStarOJ Python Agent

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
model call, 512 output tokens and 30 seconds within the caller's deadline.
`AGENT_COACH_MAX_CONCURRENT_REQUESTS` defaults to one per process. The
existing provider quota continues to bound all workflows. Session history
and consent are managed by the coach service. LangSmith tracing is disabled
for coach turns.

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
