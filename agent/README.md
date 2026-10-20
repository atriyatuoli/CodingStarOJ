# CodingStarOJ Python Agent

This service runs the LLM workflow for AI test input generation. The Java
backend calls it over HTTP and does not store the LLM API key.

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
deadline, call-limit, or workflow failure; otherwise a non-empty safe result is
returned as `PARTIAL`. `expectedOutput` is forbidden in every model response.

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

## Configuration

Copy `.env.example` to `.env`, replace the placeholders with local values, and
keep `.env` untracked. `start-agent.ps1` loads it into the process environment;
when running Python directly, export the variables before starting the service.

| Variable | Purpose | Default |
| --- | --- | --- |
| `AGENT_HOST` | HTTP listen address | `127.0.0.1` |
| `AGENT_PORT` | HTTP listen port | `8001` |
| `AGENT_API_TOKEN` | Shared token used by the Java backend | empty |
| `AGENT_MAX_CONCURRENT_REQUESTS` | Global cap for concurrent workflow/model calls | `4` |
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
# Edit .env with your endpoint, model, and private tokens before starting.
.\start-agent.ps1
```

Set `AI_AGENT_BASE_URL=http://127.0.0.1:8001` in the Java backend and set
`AI_AGENT_TOKEN` to the same private value as `AGENT_API_TOKEN`. See the
[repository README](../README.md) for backend build and startup commands.

To import or query the bundled knowledge with the configured Milvus service,
run from the `agent` directory:

```powershell
.\start-agent.ps1 -Action sync-knowledge
.\start-agent.ps1 -Action search-knowledge -Query '整数溢出和边界值'
```

The default endpoint is `http://127.0.0.1:8001/v1/test-cases/generate`.
`GET /health` is a process liveness probe. The Java backend uses the
token-protected `GET /v1/ai/health` endpoint for the teacher-facing status
indicator; that endpoint makes one minimal real LLM request and reports AI
availability without creating a problem or a generation task.

## Test

```powershell
cd agent
python -m unittest discover -s tests -v
```
