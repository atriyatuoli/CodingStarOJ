"""Bounded synchronous adapters. No automatic retries or redirects."""
from dataclasses import dataclass, field
import json
import os
from types import SimpleNamespace
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import Request
from uuid import UUID

from codingstar_agent.quota import ProviderQuota, ProviderCapacityError, ProviderQuotaUnavailable
from codingstar_agent.transport import ProviderTransport

from ..config import ROOT, SERVICE_FILE, read_env
from ..context import ContextBuilder, ContextOverflow


class Uncertain(Exception):
    """The remote operation may still be running."""


class ServiceError(Exception):
    pass


@dataclass(frozen=True)
class Connections:
    llm_base: str
    model: str
    api_key: str = field(repr=False)
    judge_url: str
    judge_token: str = field(repr=False)
    llm_quota_redis_url: str = field(repr=False)
    llm_quota_scope: str
    llm_provider_max_concurrent: int

    @classmethod
    def load(cls):
        v = {**read_env(ROOT / ".env"), **read_env(SERVICE_FILE), **os.environ}
        def get(name, default=""):
            return v.get("PROBLEM_" + name) or v.get(name) or default

        cfg = cls(get("LLM_BASE_URL").rstrip("/"), get("LLM_MODEL"), get("LLM_API_KEY"),
                  get("JUDGE_URL", get("JUDGE_SERVICE_BASE_URL", "http://127.0.0.1:8081")).rstrip("/"),
                  get("JUDGE_SERVICE_TOKEN"),
                  get("LLM_QUOTA_REDIS_URL"), get("LLM_QUOTA_SCOPE"),
                  int(get("LLM_PROVIDER_MAX_CONCURRENT", "1")))
        if not all(vars(cfg).values()) or cfg.llm_provider_max_concurrent < 1:
            raise ValueError("Missing runtime configuration")
        for endpoint in (cfg.llm_base, cfg.judge_url):
            url = urlsplit(endpoint)
            if not url.hostname or url.username or url.query or url.fragment or not (
                url.scheme == "https" or url.scheme == "http" and url.hostname in ("127.0.0.1", "localhost")
            ):
                raise ValueError("Unsafe service URL")
        return cfg


def post(url, headers, payload, timeout, *, judge=False):
    request = Request(url, json.dumps(payload).encode(), {"Content-Type": "application/json", **headers})
    transport = ProviderTransport(12 * 1024 * 1024 if judge else 512 * 1024, trust_env=not judge)
    try:
        response = transport.open(request, timeout)
    except HTTPError as exc:
        if exc.code >= 500 or exc.code == 408:
            raise Uncertain() from None
        raise ServiceError(f"HTTP_{exc.code}") from None
    except URLError as exc:
        if isinstance(exc.reason, ConnectionRefusedError):
            raise ServiceError("CONNECTION_REFUSED") from None
        raise Uncertain() from None
    except (OSError, ValueError):
        raise Uncertain() from None
    if response.status != 200:
        raise ServiceError("INVALID_STATUS")
    if judge and {k.lower(): v for k, v in response.headers.items()}.get("x-judge-protocol") != "execution-v2":
        raise ServiceError("PROTOCOL_MISMATCH")
    try:
        return json.loads(response.body)
    except (ValueError, UnicodeError):
        raise ServiceError("INVALID_RESPONSE") from None


class FunctionModel:
    def __init__(self, cfg, context=None):
        self.context = context or ContextBuilder()
        self.cfg = cfg
        self.quota = ProviderQuota(cfg)

    def decide(self, state, requirement, request_id):
        cfg = self.cfg
        try:
            payload = self.context.build(state, requirement)
        except ContextOverflow:
            raise ServiceError("CONTEXT_OVERFLOW") from None
        payload.update(model=cfg.model, stream=False, max_tokens=6000 if state.drafting else 2048, tool_choice="auto")
        try:
            permit = self.quota.acquire(SimpleNamespace(headers={
                "X-AI-Task": state.task_id, "X-AI-Request": request_id}))
        except (ProviderCapacityError, ProviderQuotaUnavailable):
            raise ServiceError("QUOTA_UNAVAILABLE") from None
        confirmed = True
        try:
            data = post(cfg.llm_base + "/chat/completions", {
                "Authorization": "Bearer " + cfg.api_key, "X-Request-ID": request_id,
            }, payload, 60)
        except Uncertain:
            confirmed = False
            raise
        finally:
            self.quota.finish(permit, confirmed)
        usage = data.get("usage") if isinstance(data, dict) else None
        tokens = usage.get("total_tokens") if isinstance(usage, dict) else 0
        tokens = tokens if type(tokens) is int and tokens >= 0 else 0
        try:
            call, = data["choices"][0]["message"]["tool_calls"]
            fn = call["function"]
            if call["type"] != "function" or not isinstance(fn["name"], str):
                raise ValueError()
            choice = {"name": fn["name"], "arguments": json.loads(fn["arguments"])}
        except (KeyError, ValueError, TypeError, IndexError, AttributeError):
            # Count a malformed completion, but never dispatch any part of it.
            choice = {}
        result = {"call": choice, "tokens": tokens}
        if self.context.retriever and not state.passive and not state.drafting:
            result["passive"] = self.context.passive
        return result


class Judge:
    def __init__(self, cfg):
        self.cfg = cfg

    def invoke(self, task_id, request_id, route, **body):
        call = {"attempt": {"taskId": "pa-" + task_id, "round": None, "attemptId": request_id},
                "executionId": str(UUID(request_id))}
        result = post(self.cfg.judge_url + "/internal/v2/" + route,
                      {"X-Judge-Token": self.cfg.judge_token, "X-Judge-Protocol": "execution-v2"},
                      {"call": call, **body}, 75, judge=True)
        try:
            data = result["data"]
            if result["code"] != 200 or data["call"] != call or not isinstance(data["result"], dict):
                raise ServiceError("INVALID_JUDGE_RESPONSE")
            return data["result"]
        except (KeyError, TypeError):
            raise ServiceError("INVALID_JUDGE_RESPONSE") from None

    def compile(self, task_id, request_id, source):
        result = self.invoke(task_id, request_id, "compilations", language="CPP17", sourceCode=source)
        if result.get("success") is False:
            return "COMPILE_ERROR", {"feedback": str(result.get("diagnostics") or result.get("message"))[:1500]}
        program = result.get("program")
        if (result.get("success") is not True or not isinstance(program, dict)
                or program.get("language") != "CPP17" or not program.get("artifact")
                or program.get("artifactUploadPath") != "/work"):
            raise ServiceError("INVALID_ARTIFACT")
        return "COMPILED", {"program": program}

    def run(self, task_id, request_id, program):
        return self.sample(task_id, request_id, program, "3\n2 -3 1\n", "3")

    def sample(self, task_id, request_id, program, stdin, expected):
        result = self.invoke(task_id, request_id, "runs", program=program, input=stdin,
                             timeLimitMs=1000, memoryLimitMb=256)
        if result.get("trustedMetrics") is not True:
            raise ServiceError("UNTRUSTED_METRICS")
        if result.get("exitCode") != 0 or any(result.get(k) is not False for k in
                                             ("timedOut", "memoryExceeded", "outputExceeded")):
            return "RUN_ERROR", {"feedback": "Program exited abnormally or exceeded limits"}
        actual = result.get("stdout")
        if not isinstance(actual, str) or actual.strip() != expected.strip():
            return "WRONG_ANSWER", {"feedback": "STD disagrees with predicted sample. Recheck math, code and sample."}
        return "SAMPLE_PASSED", {"answer": actual.strip()}
