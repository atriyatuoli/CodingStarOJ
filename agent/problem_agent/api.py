"""Internal HTTP API. Only a trusted caller may supply the authenticated teacher ID."""
import asyncio
from contextlib import asynccontextmanager
import hmac
import json
import re
from uuid import UUID

from fastapi import Depends, FastAPI, Header, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, StreamingResponse
from pydantic import BaseModel, ConfigDict, Field
from pymysql import MySQLError

from .config import Settings
from .domain import RequestConflict, TransitionDenied
from .infrastructure.milvus import Milvus
from .infrastructure.mysql import TaskStore
from .infrastructure.notifications import Notifications
from .runtime import ProblemAgent
from .loop import AgentLoop, configured_loop


class CreateTask(BaseModel):
    model_config = ConfigDict(extra="forbid")
    requirement: str = Field(min_length=1, max_length=8192)


class ReviewDecision(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    version: int = Field(ge=1)
    decision: str = Field(pattern="^(approve|return)$")
    reason: str = Field(default="", max_length=1000)


def create_app(settings=None, store=None, loop_factory=configured_loop):
    settings = settings or Settings.load()
    store = store or TaskStore()
    notifications = Notifications(settings)
    knowledge = Milvus(settings.milvus_uri, settings.milvus_token,
                       settings.database, settings.collection)

    @asynccontextmanager
    async def lifespan(app):
        try:
            yield
        finally:
            await notifications.redis.aclose()

    app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)

    async def authenticate(authorization: str = Header("")):
        if not hmac.compare_digest(authorization.encode(), ("Bearer " + settings.api_token).encode()):
            raise HTTPException(401, "UNAUTHORIZED")

    async def teacher(x_teacher_id: str = Header(""), _=Depends(authenticate)):
        if not re.fullmatch(r"[1-9][0-9]{0,18}", x_teacher_id) or int(x_teacher_id) >= 2**63:
            raise HTTPException(400, "INVALID_TEACHER")
        return ProblemAgent(store, owner=x_teacher_id)

    @app.exception_handler(RequestValidationError)
    async def invalid(request, exc):
        return JSONResponse({"error": "INVALID_REQUEST"}, status_code=422)

    @app.exception_handler(KeyError)
    async def missing(request, exc):
        return JSONResponse({"error": "TASK_NOT_FOUND"}, status_code=404)

    @app.exception_handler(TransitionDenied)
    async def conflict(request, exc):
        return JSONResponse({"error": "TRANSITION_DENIED", "state": exc.state}, status_code=409)

    @app.exception_handler(MySQLError)
    async def unavailable(request, exc):
        return JSONResponse({"error": "STORE_UNAVAILABLE"}, status_code=503)

    @app.get("/health")
    async def health(_=Depends(authenticate)):
        async def probe(coro):
            try:
                return bool(await asyncio.wait_for(coro, timeout=5))
            except Exception:
                return False

        mysql, redis, milvus = await asyncio.gather(
            probe(asyncio.to_thread(store.check)), probe(notifications.redis.ping()),
            probe(asyncio.to_thread(knowledge.check)))
        return JSONResponse({"mysql": mysql, "redis": redis, "milvus": milvus},
                            status_code=200 if mysql else 503)

    @app.post("/v1/tasks")
    async def create(body: CreateTask, idempotency_key: str = Header(""), agent=Depends(teacher)):
        try:
            return await asyncio.to_thread(agent.create, idempotency_key, body.requirement)
        except RequestConflict:
            return JSONResponse({"error": "REQUEST_CONFLICT"}, status_code=409)
        except ValueError:
            return JSONResponse({"error": "INVALID_REQUEST"}, status_code=422)

    @app.get("/v1/tasks/{task_id}")
    def show(task_id: UUID, agent=Depends(teacher)):
        return agent.show(task_id.hex)

    @app.post("/v1/tasks/{task_id}/generate")
    async def generate(task_id: UUID, agent=Depends(teacher)):
        await asyncio.to_thread(agent.show, task_id.hex)
        try:
            runner = await asyncio.to_thread(loop_factory, agent)
        except ValueError:
            raise HTTPException(503, "GENERATION_NOT_CONFIGURED") from None
        state = await asyncio.to_thread(runner.generate, task_id.hex)
        await notifications.publish(task_id.hex, state["sequence"])
        return state

    @app.get("/v1/tasks/{task_id}/review")
    def review(task_id: UUID, agent=Depends(teacher)):
        return JSONResponse(AgentLoop(agent).review(task_id.hex), headers={"Cache-Control": "no-store"})

    @app.get("/v1/tasks/{task_id}/timeline")
    def timeline(task_id: UUID, agent=Depends(teacher)):
        return JSONResponse(agent.timeline(task_id.hex), headers={"Cache-Control": "no-store"})

    @app.post("/v1/tasks/{task_id}/review")
    async def decide_review(task_id: UUID, body: ReviewDecision, agent=Depends(teacher)):
        try:
            state = await asyncio.to_thread(AgentLoop(agent).decide_review, task_id.hex,
                                            body.version, body.decision, body.reason)
        except ValueError:
            raise HTTPException(422, "INVALID_REVIEW") from None
        await notifications.publish(task_id.hex, state["sequence"])
        return state

    @app.post("/v1/tasks/{task_id}/explore")
    async def explore(task_id: UUID, agent=Depends(teacher)):
        await asyncio.to_thread(agent.show, task_id.hex)
        try:
            runner = loop_factory(agent)
        except ValueError:
            raise HTTPException(503, "EXPLORATION_NOT_CONFIGURED") from None
        state = await asyncio.to_thread(runner.run, task_id.hex)
        await notifications.publish(task_id.hex, state["sequence"])
        return state

    @app.post("/v1/tasks/{task_id}/lessons/approve")
    async def approve_lessons(task_id: UUID, agent=Depends(teacher)):
        try:
            codes = await asyncio.to_thread(agent.approve_lessons, task_id.hex)
        except TransitionDenied as exc:
            return JSONResponse({"error": "TRANSITION_DENIED", "state": exc.state}, status_code=409)
        state = await asyncio.to_thread(agent.show, task_id.hex)
        await notifications.publish(task_id.hex, state["sequence"])
        return {"approved": codes, "sequence": state["sequence"]}

    @app.post("/v1/tasks/{task_id}/control/{command}")
    async def control(task_id: UUID, command: str, agent=Depends(teacher)):
        if command not in {"pause", "resume", "cancel"}:
            raise HTTPException(400, "INVALID_COMMAND")
        try:
            state = await asyncio.to_thread(AgentLoop(agent).control, task_id.hex, command)
        except TransitionDenied as exc:
            return JSONResponse({"error": "TRANSITION_DENIED", "state": exc.state}, status_code=409)
        await notifications.publish(task_id.hex, state["sequence"])
        return state

    @app.post("/v1/tasks/{task_id}/write")
    async def write(task_id: UUID, agent=Depends(teacher)):
        state = await asyncio.to_thread(agent.write_scripted, task_id.hex)
        await notifications.publish(task_id.hex, state["sequence"])
        return state

    @app.post("/v1/tasks/{task_id}/verify")
    def verify(task_id: UUID, agent=Depends(teacher)):
        try:
            return agent.check_verification_request(task_id.hex)
        except TransitionDenied as exc:
            return JSONResponse({"error": "TRANSITION_DENIED", "state": exc.state}, status_code=409)

    @app.get("/v1/tasks/{task_id}/events")
    async def events(task_id: UUID, request: Request, last_event_id: str = Header("0"),
                     agent=Depends(teacher)):
        if not re.fullmatch(r"[0-9]{1,18}", last_event_id):
            raise HTTPException(400, "INVALID_CURSOR")
        after = int(last_event_id)
        current = await asyncio.to_thread(agent.show, task_id.hex)
        if after > current["sequence"]:
            raise HTTPException(409, "CURSOR_AHEAD")

        async def stream():
            cursor = after
            async with notifications.subscribe(task_id.hex) as channel:
                while not await request.is_disconnected():
                    # Subscribe before reading history to close the initial handoff gap.
                    history = await asyncio.to_thread(agent.history, task_id.hex)
                    for state in history[cursor:]:
                        cursor = state["sequence"]
                        yield f"id: {cursor}\nevent: progress\ndata: {json.dumps(state)}\n\n"
                    yield ": heartbeat\n\n"
                    await notifications.wait(channel)

        return StreamingResponse(stream(), media_type="text/event-stream",
                                 headers={"Cache-Control": "no-store", "X-Accel-Buffering": "no"})

    return app
