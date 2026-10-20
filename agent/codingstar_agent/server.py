from __future__ import annotations

from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hmac
import json
from threading import BoundedSemaphore
from typing import Any, Callable

from .config import Settings
from .llm_client import LlmClient, LlmError, LlmTimeoutError
from .problem_schemas import ProblemGenerationRequest, ProblemRepairRequest
from .problem_workflow import ProblemGenerationWorkflow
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
        self.request_slots = BoundedSemaphore(settings.max_concurrent_requests)
        # This semaphore is shared by all workflows in this process, not just
        # the five roles inside one problem request.
        self.llm_slots = BoundedSemaphore(settings.max_concurrent_requests)
        client = LlmClient(settings, outbound_slots=self.llm_slots)
        self.generate = generate or client.generate
        self.extract = extract or client.extract_input_spec
        problem_workflow = ProblemGenerationWorkflow(client, settings)
        self.generate_problem = generate_problem or problem_workflow.run
        self.repair_problem = repair_problem or problem_workflow.repair
        self.check_ai = check_ai or client.check_health


class AgentRequestHandler(BaseHTTPRequestHandler):
    server: AgentServer

    def do_GET(self) -> None:
        if self.path == "/health":
            self._write_json(HTTPStatus.OK, {"status": "ok"})
            return
        if self.path == "/v1/ai/health":
            if not self._authorized():
                self._write_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"})
                return
            if not self.server.request_slots.acquire(blocking=False):
                self._write_json(HTTPStatus.TOO_MANY_REQUESTS, {"error": "agent is busy"})
                return
            try:
                available = bool(self.server.check_ai())
                self._write_json(
                    HTTPStatus.OK,
                    {"status": "ok" if available else "down", "ready": available},
                )
            except LlmTimeoutError:
                self._write_json(HTTPStatus.GATEWAY_TIMEOUT, {"status": "down", "ready": False})
            except LlmError:
                self._write_json(HTTPStatus.BAD_GATEWAY, {"status": "down", "ready": False})
            except Exception:
                self._write_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"status": "down", "ready": False})
            finally:
                self.server.request_slots.release()
            return
        self._write_json(HTTPStatus.NOT_FOUND, {"error": "not found"})

    def do_POST(self) -> None:
        handlers = {
            "/v1/test-cases/generate": (GenerateRequest.from_json, self.server.generate),
            "/v1/input-spec/extract": (InputSpecExtractRequest.from_json, self.server.extract),
            "/v1/problems/generate": (ProblemGenerationRequest.from_json, self.server.generate_problem),
            "/v1/problems/repair": (ProblemRepairRequest.from_json, self.server.repair_problem),
        }
        route = handlers.get(self.path)
        if route is None:
            self._write_json(HTTPStatus.NOT_FOUND, {"error": "not found"})
            return
        if not self._authorized():
            self._write_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"})
            return
        if not self.server.request_slots.acquire(blocking=False):
            self._write_json(HTTPStatus.TOO_MANY_REQUESTS, {"error": "agent is busy"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            request_limit = (
                MAX_PROBLEM_REPAIR_REQUEST_BYTES
                if self.path == "/v1/problems/repair"
                else MAX_REQUEST_BYTES
            )
            if length <= 0 or length > request_limit:
                raise ValidationError("request body size is invalid")
            payload = json.loads(self.rfile.read(length).decode("utf-8"))
            request_type, handler = route
            result = handler(request_type(payload))
            self._write_json(HTTPStatus.OK, result)
        except (UnicodeDecodeError, json.JSONDecodeError) as exc:
            self._write_json(HTTPStatus.BAD_REQUEST, {"error": "request body must be valid JSON"})
        except ValidationError as exc:
            self._write_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
        except LlmTimeoutError as exc:
            self._write_json(HTTPStatus.GATEWAY_TIMEOUT, {"error": str(exc)})
        except LlmError as exc:
            self._write_json(HTTPStatus.BAD_GATEWAY, {"error": str(exc)})
        except Exception:
            self._write_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": "agent request failed"})
        finally:
            self.server.request_slots.release()

    def log_message(self, format: str, *args: object) -> None:
        return

    def _authorized(self) -> bool:
        expected = self.server.settings.agent_api_token.encode("utf-8")
        supplied = self.headers.get("X-Agent-Token", "").encode("utf-8")
        return hmac.compare_digest(supplied, expected)

    def _write_json(self, status: HTTPStatus, payload: dict[str, Any]) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status.value)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
