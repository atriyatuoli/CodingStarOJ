from __future__ import annotations

from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hmac
import json
import logging
import os
import re
from socket import SHUT_WR
from uuid import uuid4
from threading import BoundedSemaphore, Condition
from time import monotonic
from typing import Any, Callable

from .config import Settings
from .chat import Chat, parse_chat
from .coach import CoachWorkflow, parse_step
from .llm_client import LlmClient, LlmError, LlmTimeoutError, LlmCapacityError
from .problem_schemas import ProblemGenerationRequest, ProblemRepairRequest
from .problem_workflow import ProblemGenerationWorkflow, ProblemFailure
from .invocation import Invocation, current_invocation
from .checkpoint import Checkpoint
from .coordination import CoordinationUnavailable, ProbeLimiter
from .knowledge import current_retrieval_audit
from .schemas import (
    GenerateRequest,
    InputSpecExtractRequest,
    ValidationError,
)


MAX_REQUEST_BYTES = 512 * 1024
MAX_PROBLEM_REPAIR_REQUEST_BYTES = 2 * 1024 * 1024


class AgentServer(ThreadingHTTPServer):
    # Do not allow two local Agent instances to bind the same port.  On
    # Windows SO_REUSEADDR can otherwise make stale and fresh configurations
    # coexist, causing requests to be routed nondeterministically.
    allow_reuse_address = False
    daemon_threads = True

    def __init__(
        self,
        server_address: tuple[str, int],
        settings: Settings,
        generate: Callable[[GenerateRequest], dict[str, Any]] | None = None,
        extract: Callable[[InputSpecExtractRequest], dict[str, Any]] | None = None,
        generate_problem: Callable[[ProblemGenerationRequest], dict[str, Any]] | None = None,
        repair_problem: Callable[[ProblemRepairRequest], dict[str, Any]] | None = None,
        check_ai: Callable[[], bool] | None = None,
    ) -> None:
        if not settings.agent_api_token.strip():
            raise ValueError("AGENT_API_TOKEN is required")
        super().__init__(server_address, AgentRequestHandler)
        self.settings = settings
        self._state = Condition()
        self._problem_requests: dict[str, Invocation] = {}
        self._draining = False
        self._discovery_ready = not settings.nacos_enabled
        self._active_requests = 0
        self.instance_id = uuid4().hex
        self._request_metrics: dict[tuple[str, int], dict[str, Any]] = {}
        self.request_slots = BoundedSemaphore(settings.max_concurrent_requests)
        self.coach_slots = BoundedSemaphore(settings.coach_max_concurrent_requests)
        # This semaphore is shared by all workflows in this process, not just
        # the five roles inside one problem request.
        self.llm_slots = BoundedSemaphore(settings.max_concurrent_requests)
        client = LlmClient(settings, outbound_slots=self.llm_slots)
        self.generate = generate or client.generate
        self.extract = extract or client.extract_input_spec
        problem_workflow = ProblemGenerationWorkflow(client, settings)
        self.generate_problem = generate_problem or problem_workflow.run
        self.repair_problem = repair_problem or problem_workflow.repair
        self.review_problem = problem_workflow.review_checked
        self.check_ai = check_ai or client.check_health
        self.coach = CoachWorkflow(client, settings).run
        self.chat = Chat(client, settings).run
        self.probe_limiter = ProbeLimiter(settings)

    def server_close(self) -> None:
        try:
            super().server_close()
        finally:
            self.probe_limiter.close()

    @property
    def ready(self) -> bool:
        with self._state:
            return not self._draining and self._discovery_ready

    def set_discovery_ready(self, ready: bool) -> None:
        with self._state:
            self._discovery_ready = ready

    def begin_draining(self) -> None:
        with self._state:
            self._draining = True

    def accept_request(self, *, coach: bool = False) -> HTTPStatus:
        with self._state:
            if self._draining or not self._discovery_ready:
                return HTTPStatus.SERVICE_UNAVAILABLE
            slots = self.coach_slots if coach else self.request_slots
            if not slots.acquire(blocking=False):
                return HTTPStatus.TOO_MANY_REQUESTS
            self._active_requests += 1
            return HTTPStatus.OK

    def release_request(self, *, coach: bool = False) -> None:
        with self._state:
            slots = self.coach_slots if coach else self.request_slots
            slots.release()
            self._active_requests -= 1
            self._state.notify_all()

    def wait_for_requests(self, timeout: float) -> bool:
        deadline = monotonic() + timeout
        with self._state:
            return self._state.wait_for(lambda: self._active_requests == 0,
                                        timeout=max(0, deadline - monotonic()))

    def runtime_status(self) -> dict[str, Any]:
        with self._state:
            return dict(service=self.settings.agent_service_id, instance=self.instance_id, pid=os.getpid(),
                        ready=not self._draining and self._discovery_ready, draining=self._draining,
                        registration='DISABLED' if not self.settings.nacos_enabled else
                        'ACKNOWLEDGED' if self._discovery_ready else 'UNAVAILABLE',
                        activeRequests=self._active_requests, modelCapability='NOT_CHECKED',
                        requests=[dict(value) for value in self._request_metrics.values()])

    def record_request(self, route: str, status: int, duration_ms: int) -> None:
        with self._state:
            value = self._request_metrics.setdefault((route, status),
                dict(route=route, status=status, count=0, durationMs=0))
            value['count'] += 1
            value['durationMs'] += duration_ms


class AgentRequestHandler(BaseHTTPRequestHandler):
    server: AgentServer

    def handle_one_request(self) -> None:
        self._started = monotonic()
        self.invocation = None
        super().handle_one_request()

    def do_GET(self) -> None:
        if self.path == "/v1/problems/progress":
            if not self._authorized():
                self._write_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"})
                return
            with self.server._state:
                active = self.server._problem_requests.get(self.headers.get("X-AI-Request", ""))
            if (active is None or active.remaining() <= 0 or
                    any(self.headers.get(k) != v for k, v in active.headers.items())):
                self._write_json(HTTPStatus.NOT_FOUND, {"error": "inactive request"})
                return
            snapshot = {"stages": active.stage_snapshot()}
            if (active.checkpoint and self.headers.get("X-AI-Checkpoint") == "1"
                    and self.headers.get("X-AI-Saved-Events") != str(len(snapshot["stages"]))):
                snapshot["checkpoint"] = active.checkpoint.snapshot()
            self._write_json(HTTPStatus.OK, snapshot,
                             {**active.headers, "Cache-Control": "no-store"})
            return
        if self.path == '/v1/runtime':
            if not self._authorized():
                self._write_json(HTTPStatus.UNAUTHORIZED, {'error': 'unauthorized'})
                return
            self._write_json(HTTPStatus.OK, self.server.runtime_status())
            return
        if self.path == "/health":
            self._write_json(HTTPStatus.OK, {"status": "ok"})
            return
        if self.path == "/ready":
            ready = self.server.ready
            self._write_json(HTTPStatus.OK if ready else HTTPStatus.SERVICE_UNAVAILABLE,
                             {"status": "ok" if ready else "down", "ready": ready})
            return
        if self.path == "/v1/ai/health":
            if not self._authorized():
                self._write_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"})
                return
            status = self.server.accept_request()
            if status != HTTPStatus.OK:
                self._write_json(status, {"error": "agent is busy or not ready"})
                return
            try:
                if not self.server.probe_limiter.acquire():
                    self._write_json(HTTPStatus.TOO_MANY_REQUESTS, {'error': 'model probe rate limit reached'},
                                     {'Retry-After': str(self.server.probe_limiter.interval)})
                    return
                available = bool(self.server.check_ai())
                self._write_json(
                    HTTPStatus.OK,
                    {"status": "ok" if available else "down", "ready": available},
                )
            except CoordinationUnavailable:
                self._write_json(HTTPStatus.SERVICE_UNAVAILABLE, {'error': 'model probe coordination unavailable'})
            except LlmTimeoutError:
                self._write_json(HTTPStatus.GATEWAY_TIMEOUT, {"status": "down", "ready": False})
            except LlmError:
                self._write_json(HTTPStatus.BAD_GATEWAY, {"status": "down", "ready": False})
            except Exception:
                self._write_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"status": "down", "ready": False})
            finally:
                self.server.release_request()
            return
        self._write_json(HTTPStatus.NOT_FOUND, {"error": "not found"})

    def do_POST(self) -> None:
        self.invocation = None
        handlers = {
            "/v1/coach/step": (parse_step, self.server.coach),
            "/v1/coach/chat": (parse_chat, self.server.chat),
            "/v1/test-cases/generate": (GenerateRequest.from_json, self.server.generate),
            "/v1/input-spec/extract": (InputSpecExtractRequest.from_json, self.server.extract),
            "/v1/problems/generate": (ProblemGenerationRequest.from_json, self.server.generate_problem),
            "/v1/problems/repair": (ProblemRepairRequest.from_json, self.server.repair_problem),
            "/v1/problems/review": (lambda payload: payload, self.server.review_problem),
        }
        route = handlers.get(self.path)
        if route is None:
            self._write_json(HTTPStatus.NOT_FOUND, {"error": "not found"})
            return
        if not self._authorized():
            self._write_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"}, {"Connection": "close"})
            self._finish_rejected_post()
            return
        try:
            self.invocation = Invocation.from_headers(self.headers, required=self.server.settings.nacos_enabled)
        except ValidationError:
            self._discard_body()
            self._write_json(HTTPStatus.BAD_REQUEST, {"error": "invalid AI invocation context"})
            return
        if self.invocation is not None and self.invocation.remaining() <= 0:
            self._discard_body()
            self._write_json(HTTPStatus.REQUEST_TIMEOUT, {"error": "AI business deadline reached before acceptance"})
            return
        coach = self.path in ('/v1/coach/step', '/v1/coach/chat')
        status = self.server.accept_request(coach=coach)
        if status != HTTPStatus.OK:
            self._discard_body()
            self._write_json(status, {"error": "agent is busy or not ready"})
            return
        token = current_invocation.set(self.invocation)
        retrieval_token = current_retrieval_audit.set(None)
        progress_key = None
        try:
            if (self.invocation and self.path in {"/v1/problems/generate", "/v1/problems/repair", "/v1/problems/review"}
                    and self.invocation.headers["X-AI-Task"].startswith("apg_")):
                key = self.invocation.headers["X-AI-Request"]
                with self.server._state:
                    if key not in self.server._problem_requests:
                        self.server._problem_requests[key] = self.invocation
                        progress_key = key
                if progress_key is None:
                    self._write_json(HTTPStatus.CONFLICT, {"error": "duplicate active request"})
                    return
            checkpoints = (progress_key is not None and self.path == "/v1/problems/generate"
                           and self.headers.get("X-AI-Checkpoint") == "1")
            if progress_key is not None:
                limit = self.headers.get("X-AI-Model-Limit", "64")
                if not re.fullmatch(r"[1-9][0-9]?", limit) or int(limit) > 64:
                    raise ValidationError("invalid model budget")
                self.invocation.model_limit = int(limit)
                self.invocation.generator = self.headers.get("X-AI-Generator") == "cpp17-v1"
                self.invocation.sandbox_review = self.headers.get("X-AI-Review") == "sandbox-v1"
            if self.path == "/v1/problems/review" and (not progress_key or not self.invocation.sandbox_review):
                raise ValidationError("sandbox review requires an authenticated problem invocation")
            length = int(self.headers.get("Content-Length", "0"))
            request_limit = (
                MAX_PROBLEM_REPAIR_REQUEST_BYTES
                if self.path in {"/v1/problems/repair", "/v1/problems/review"} or checkpoints or (
                    progress_key and self.invocation.sandbox_review and self.path == "/v1/problems/generate")
                else MAX_REQUEST_BYTES
            )
            if length <= 0 or length > request_limit:
                raise ValidationError("request body size is invalid")
            if self.invocation is not None:
                self.connection.settimeout(max(0.001, self.invocation.remaining()))
            payload = json.loads(self.rfile.read(length).decode("utf-8"))
            if (progress_key and self.path == "/v1/problems/generate" and self.invocation.sandbox_review
                    and isinstance(payload, dict)):
                phase = payload.pop("_phase", "draft")
                if phase == "draft":
                    self.invocation.draft_only = True
                elif phase == "tests" and isinstance(payload.get("_approved"), dict):
                    self.invocation.approved_draft = payload.pop("_approved")
                    if "_testRetry" in payload:
                        previous = payload.pop("_testRetry")
                        if previous not in ("GENERATOR_INVALID", "GENERATOR_DUPLICATE"):
                            raise ValidationError("invalid test retry reason")
                        self.invocation.test_retry = previous
                else:
                    raise ValidationError("invalid generation phase")
            if checkpoints and isinstance(payload, dict):
                self.invocation.checkpoint = Checkpoint(payload.pop("_resume", None))
            request_type, handler = route
            result = handler(request_type(payload))
            if self.invocation is not None and self.invocation.remaining() <= 0:
                raise LlmTimeoutError('AI invocation deadline reached; remote cancellation is not confirmed')
            self._write_json(HTTPStatus.OK, result)
        except (UnicodeDecodeError, json.JSONDecodeError) as exc:
            self._write_json(HTTPStatus.BAD_REQUEST, {"error": "request body must be valid JSON"})
        except ValidationError as exc:
            self._write_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
        except ProblemFailure as exc:
            diagnostic = {"stage": exc.stage, "rule": exc.rule}
            self._write_json(HTTPStatus.BAD_GATEWAY, {"error": "problem generation failed", "diagnostic": diagnostic})
        except LlmCapacityError:
            status = HTTPStatus.TOO_MANY_REQUESTS if self.invocation is not None and self.invocation.model_calls == 0 else HTTPStatus.BAD_GATEWAY
            self._write_generation_error(status, 'shared provider quota is full')
        except LlmTimeoutError as exc:
            self._write_generation_error(HTTPStatus.GATEWAY_TIMEOUT, str(exc))
        except LlmError as exc:
            self._write_generation_error(HTTPStatus.BAD_GATEWAY, str(exc))
        except Exception:
            self._write_generation_error(HTTPStatus.INTERNAL_SERVER_ERROR, 'agent request failed')
        finally:
            if progress_key is not None:
                with self.server._state:
                    self.server._problem_requests.pop(progress_key, None)
            current_retrieval_audit.reset(retrieval_token)
            current_invocation.reset(token)
            self.server.release_request(coach=coach)

    def _write_generation_error(self, status: HTTPStatus, message: str) -> None:
        payload = {'error': message}
        audit = current_retrieval_audit.get()
        if self.path == '/v1/test-cases/generate' and audit is not None:
            payload['_meta'] = {'retrieval': audit}
        self._write_json(status, payload)

    def log_message(self, format: str, *args: object) -> None:
        return

    def _finish_rejected_post(self) -> None:
        # Send the denial and FIN first. Windows can otherwise reset the connection
        # while a client is still uploading. Never wait for a declared body length.
        try:
            self.wfile.flush()
            self.connection.shutdown(SHUT_WR)
            deadline = monotonic() + 0.1
            remaining = 64 * 1024
            while remaining > 0:
                timeout = deadline - monotonic()
                if timeout <= 0:
                    break
                self.connection.settimeout(timeout)
                chunk = self.rfile.read1(min(8192, remaining))
                if not chunk:
                    break
                remaining -= len(chunk)
        except OSError:
            pass  # peer closed or the bounded grace period elapsed

    def _discard_body(self) -> None:
        # A bounded drain lets Windows deliver the rejection instead of resetting
        # a connection that still has unread request bytes. No workflow is started.
        try:
            length = int(self.headers.get('Content-Length', '0'))
            if 0 < length <= MAX_PROBLEM_REPAIR_REQUEST_BYTES:
                self.connection.settimeout(0.2)
                self.rfile.read(length)
        except (ValueError, OSError):
            pass

    def _authorized(self) -> bool:
        expected = self.server.settings.agent_api_token.encode("utf-8")
        supplied = self.headers.get("X-Agent-Token", "").encode("utf-8")
        return hmac.compare_digest(supplied, expected)

    def _write_json(self, status: HTTPStatus, payload: dict[str, Any], headers: dict[str, str] | None = None) -> None:
        if self.path in {"/v1/problems/generate", "/v1/problems/repair", "/v1/problems/review"} and getattr(self, "invocation", None):
            stages = self.invocation.stage_snapshot()
            if stages:
                payload = {**payload, "_meta": {**payload.get("_meta", {}), "stages": stages}}
                if self.invocation.checkpoint:
                    payload["_meta"]["checkpoint"] = self.invocation.checkpoint.snapshot()
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status.value)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        invocation = getattr(self, 'invocation', None)
        if invocation is not None:
            for name, value in invocation.headers.items():
                self.send_header(name, value)
        self.end_headers()
        try:
            self.wfile.write(body)
        finally:
            routes = {'/v1/input-spec/extract', '/v1/test-cases/generate', '/v1/problems/generate',
                      '/v1/problems/repair', '/v1/problems/review', '/v1/ai/health', '/v1/coach/step', '/v1/coach/chat'}
            if self.path in routes:
                elapsed = max(0, int((monotonic() - self._started) * 1000))
                self.server.record_request(self.path, int(status), elapsed)
                supplied = self.headers.get_all('X-Request-Id', [])
                request_id = supplied[0] if len(supplied) == 1 and re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._-]{0,63}', supplied[0]) else str(uuid4())
                record = dict(event='agent.request', instance=self.server.instance_id, requestId=request_id,
                              route=self.path, status=int(status), durationMs=elapsed)
                if "diagnostic" in payload and status >= 500:
                    record["diagnostic"] = payload["diagnostic"]
                if invocation is not None:
                    record.update(task=invocation.headers['X-AI-Task'], attempt=invocation.headers['X-AI-Attempt'],
                                  aiRequest=invocation.headers['X-AI-Request'], modelCalls=invocation.model_calls)
                logging.getLogger('codingstar_agent.requests').info(json.dumps(record))
