from __future__ import annotations

import asyncio
import os
import signal
import sys
from threading import Event

from .config import Settings
from .knowledge import KnowledgeError, MilvusKnowledgeBase
from .server import AgentServer
from .runtime import AgentDrainTimeout, run_agent


def main() -> None:
    settings = Settings.from_env()
    if settings.rag_enabled and settings.rag_sync_on_start:
        try:
            summary = MilvusKnowledgeBase(settings).sync()
            print(f"Milvus knowledge synchronized: {summary['files']} files, {summary['chunks']} chunks")
        except (KnowledgeError, OSError, UnicodeError):
            print('Milvus knowledge synchronization unavailable; generation will report retrieval status.')
    server = AgentServer((settings.host, settings.port), settings)
    stop = Event()
    for name in ('SIGINT', 'SIGTERM', 'SIGBREAK'):
        if hasattr(signal, name):
            signal.signal(getattr(signal, name), lambda *_: stop.set())
    try:
        asyncio.run(run_agent(server, stop))
    except AgentDrainTimeout:
        # ThreadPoolExecutor workers are joined by Python's interpreter exit hook,
        # even when their parent HTTP handler is a daemon. Only after deregistration
        # and SDK/listener cleanup may the process owner bypass that unbounded join.
        try:
            sys.stdout.flush()
            sys.stderr.flush()
        finally:
            os._exit(2)
    except Exception:
        # SDK/provider exceptions may carry credentials; keep details in private SDK logs.
        raise SystemExit('Agent startup or discovery failed; inspect private runtime logs.') from None


if __name__ == "__main__":
    main()
