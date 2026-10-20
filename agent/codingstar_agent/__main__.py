from __future__ import annotations

from .config import Settings
from .knowledge import KnowledgeError, MilvusKnowledgeBase
from .server import AgentServer


def main() -> None:
    settings = Settings.from_env()
    if settings.rag_enabled and settings.rag_sync_on_start:
        try:
            summary = MilvusKnowledgeBase(settings).sync()
            print(f"Milvus knowledge synchronized: {summary['files']} files, {summary['chunks']} chunks")
        except (KnowledgeError, OSError, UnicodeError):
            print('Milvus knowledge synchronization unavailable; generation will report retrieval status.')
    server = AgentServer((settings.host, settings.port), settings)
    print(f"CodingStarOJ agent listening on http://{settings.host}:{settings.port}")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
