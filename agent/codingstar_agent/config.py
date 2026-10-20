from __future__ import annotations

from dataclasses import dataclass, field
import math
import os
from pathlib import Path
import re
from urllib.parse import urlsplit


def _boolean_env(name: str, default: bool) -> bool:
    value = os.getenv(name)
    if value is None:
        return default
    return value.strip().lower() in {"1", "true", "yes", "on"}


@dataclass(frozen=True)
class Settings:
    host: str
    port: int
    agent_api_token: str
    llm_base_url: str
    llm_api_key: str
    llm_model: str
    llm_timeout_seconds: float
    llm_max_response_bytes: int
    llm_structured_output: bool
    llm_problem_stage_timeout_seconds: float = 120.0
    llm_workflow_timeout_seconds: float = 720.0
    llm_workflow_max_rounds: int = 2
    max_candidate_input_bytes: int = 65536
    max_concurrent_requests: int = 4
    temperature: float = 0.3
    llm_workflow_max_parallel_stages: int = 4
    llm_workflow_max_validation_retries: int = 1
    llm_max_transport_retries: int = 1
    llm_health_timeout_seconds: float = 30.0
    rag_enabled: bool = False
    rag_sync_on_start: bool = True
    milvus_uri: str = ''
    milvus_token: str = field(default='', repr=False)
    milvus_collection: str = 'codingstar_test_knowledge_v1'
    milvus_timeout_seconds: float = 3.0
    rag_top_k: int = 4
    rag_max_context_chars: int = 6000
    knowledge_dir: str = str(Path(__file__).resolve().parent.parent / 'knowledge' / 'test-cases')

    def __post_init__(self) -> None:
        if not math.isfinite(self.milvus_timeout_seconds) or not 0 < self.milvus_timeout_seconds <= 10:
            raise ValueError('MILVUS_TIMEOUT_SECONDS must be between 0 and 10')
        if not 1 <= self.rag_top_k <= 8:
            raise ValueError('RAG_TOP_K must be between 1 and 8')
        if not 500 <= self.rag_max_context_chars <= 12000:
            raise ValueError('RAG_MAX_CONTEXT_CHARS must be between 500 and 12000')
        if not re.fullmatch(r'[A-Za-z_][A-Za-z0-9_]{0,127}', self.milvus_collection):
            raise ValueError('MILVUS_COLLECTION is invalid')
        if self.rag_enabled:
            uri = urlsplit(self.milvus_uri)
            if (uri.scheme not in {'http', 'https'} or not uri.hostname or uri.username
                    or uri.password or uri.query or uri.fragment or uri.path not in {'', '/'}):
                raise ValueError('MILVUS_URI must be an HTTP(S) origin without credentials')
            if not self.milvus_token.strip() or '\n' in self.milvus_token or '\r' in self.milvus_token:
                raise ValueError('MILVUS_TOKEN is required when RAG_ENABLED=true')

    @classmethod
    def from_env(cls) -> "Settings":
        workflow_timeout = float(os.getenv("LLM_WORKFLOW_TIMEOUT_SECONDS", "720"))
        problem_stage_timeout = float(os.getenv("LLM_PROBLEM_STAGE_TIMEOUT_SECONDS", "120"))
        workflow_max_rounds = int(os.getenv("LLM_WORKFLOW_MAX_ROUNDS", "2"))
        if workflow_timeout <= 0:
            raise ValueError("LLM_WORKFLOW_TIMEOUT_SECONDS must be positive")
        if problem_stage_timeout <= 0:
            raise ValueError("LLM_PROBLEM_STAGE_TIMEOUT_SECONDS must be positive")
        if not 0 <= workflow_max_rounds <= 2:
            raise ValueError("LLM_WORKFLOW_MAX_ROUNDS must be between 0 and 2")
        workflow_max_parallel_stages = int(os.getenv("LLM_WORKFLOW_MAX_PARALLEL_STAGES", "4"))
        if not 1 <= workflow_max_parallel_stages <= 5:
            raise ValueError("LLM_WORKFLOW_MAX_PARALLEL_STAGES must be between 1 and 5")
        workflow_max_validation_retries = int(os.getenv("LLM_WORKFLOW_MAX_VALIDATION_RETRIES", "1"))
        if not 0 <= workflow_max_validation_retries <= 2:
            raise ValueError("LLM_WORKFLOW_MAX_VALIDATION_RETRIES must be between 0 and 2")
        max_transport_retries = int(os.getenv("LLM_MAX_TRANSPORT_RETRIES", "1"))
        if not 0 <= max_transport_retries <= 3:
            raise ValueError("LLM_MAX_TRANSPORT_RETRIES must be between 0 and 3")
        max_candidate_input_bytes = int(os.getenv("AGENT_MAX_CANDIDATE_INPUT_BYTES", "65536"))
        if max_candidate_input_bytes <= 0:
            raise ValueError("AGENT_MAX_CANDIDATE_INPUT_BYTES must be positive")
        # Total envelope for one readiness probe. It must leave room for at least
        # one retry after a single attempt times out, otherwise a single provider
        # hiccup consumes the whole budget and the retry never runs.
        health_timeout = float(os.getenv("LLM_HEALTH_TIMEOUT_SECONDS", "30"))
        if health_timeout <= 0:
            raise ValueError("LLM_HEALTH_TIMEOUT_SECONDS must be positive")
        return cls(
            host=os.getenv("AGENT_HOST", "127.0.0.1"),
            port=int(os.getenv("AGENT_PORT", "8001")),
            agent_api_token=os.getenv("AGENT_API_TOKEN", ""),
            llm_base_url=os.getenv("LLM_BASE_URL", ""),
            llm_api_key=os.getenv("LLM_API_KEY", ""),
            llm_model=os.getenv("LLM_MODEL", "gpt-5.1"),
            llm_timeout_seconds=float(os.getenv("LLM_TIMEOUT_SECONDS", "60")),
            llm_max_response_bytes=int(os.getenv("LLM_MAX_RESPONSE_BYTES", "1048576")),
            llm_structured_output=_boolean_env("LLM_STRUCTURED_OUTPUT", True),
            llm_problem_stage_timeout_seconds=problem_stage_timeout,
            llm_workflow_timeout_seconds=workflow_timeout,
            llm_workflow_max_rounds=workflow_max_rounds,
            max_candidate_input_bytes=max_candidate_input_bytes,
            max_concurrent_requests=max(1, int(os.getenv("AGENT_MAX_CONCURRENT_REQUESTS", "4"))),
            temperature=float(os.getenv("LLM_TEMPERATURE", "0.3")),
            llm_workflow_max_parallel_stages=workflow_max_parallel_stages,
            llm_workflow_max_validation_retries=workflow_max_validation_retries,
            llm_max_transport_retries=max_transport_retries,
            llm_health_timeout_seconds=health_timeout,
            rag_enabled=_boolean_env('RAG_ENABLED', False),
            rag_sync_on_start=_boolean_env('RAG_SYNC_ON_START', True),
            milvus_uri=os.getenv('MILVUS_URI', ''),
            milvus_token=os.getenv('MILVUS_TOKEN', ''),
            milvus_collection=os.getenv('MILVUS_COLLECTION', 'codingstar_test_knowledge_v1'),
            milvus_timeout_seconds=float(os.getenv('MILVUS_TIMEOUT_SECONDS', '3')),
            rag_top_k=int(os.getenv('RAG_TOP_K', '4')),
            rag_max_context_chars=int(os.getenv('RAG_MAX_CONTEXT_CHARS', '6000')),
            knowledge_dir=os.getenv('KNOWLEDGE_DIR', cls.knowledge_dir),
        )
