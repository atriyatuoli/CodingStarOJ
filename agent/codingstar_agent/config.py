from __future__ import annotations

from dataclasses import dataclass, field
import math
import ipaddress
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
    llm_health_min_interval_seconds: int = 60
    rag_enabled: bool = False
    rag_sync_on_start: bool = False
    milvus_uri: str = ''
    milvus_token: str = field(default='', repr=False)
    milvus_collection: str = 'codingstar_test_knowledge_v1'
    milvus_timeout_seconds: float = 3.0
    rag_top_k: int = 4
    rag_max_context_chars: int = 6000
    knowledge_dir: str = str(Path(__file__).resolve().parent.parent / 'knowledge' / 'test-cases')
    nacos_enabled: bool = False
    nacos_server_addr: str = '127.0.0.1:8848'
    nacos_namespace: str = 'codingstar-dev'
    nacos_group: str = 'CODINGSTAR_OJ'
    nacos_username: str = ''
    nacos_password: str = field(default='', repr=False)
    agent_service_id: str = 'oj-agent'
    advertised_ip: str = ''
    nacos_runtime_dir: str = '.runtime/nacos'
    nacos_startup_timeout_seconds: float = 20.0
    shutdown_grace_seconds: float = 30.0
    stop_file: str = ''
    problem_answer_log_dir: str = ''
    llm_problem_reasoning_effort: str = ''
    llm_quota_redis_url: str = field(default='', repr=False)
    llm_quota_scope: str = 'codingstar:ai:provider:default'
    llm_provider_max_concurrent: int = 4
    coach_local_free: bool = False
    coach_ollama_cloud: bool = False
    coach_max_concurrent_requests: int = 1

    def __post_init__(self) -> None:
        if not 1 <= self.coach_max_concurrent_requests <= 8:
            raise ValueError('AGENT_COACH_MAX_CONCURRENT_REQUESTS must be between 1 and 8')
        if not 1 <= self.llm_health_min_interval_seconds <= 3600:
            raise ValueError('LLM_HEALTH_MIN_INTERVAL_SECONDS must be between 1 and 3600')
        for name, value, maximum in (
            ('NACOS_STARTUP_TIMEOUT_SECONDS', self.nacos_startup_timeout_seconds, 120),
            ('AGENT_SHUTDOWN_GRACE_SECONDS', self.shutdown_grace_seconds, 750),
        ):
            if not math.isfinite(value) or not 0 < value <= maximum:
                raise ValueError(f'{name} must be positive and at most {maximum}')
        if self.nacos_enabled:
            try:
                address = ipaddress.ip_address(self.advertised_ip)
            except ValueError:
                raise ValueError('AGENT_ADVERTISED_IP must be a reachable literal IP address') from None
            if address.is_unspecified or address.is_multicast:
                raise ValueError('AGENT_ADVERTISED_IP cannot be a wildcard or multicast address')
            if not self.nacos_server_addr.strip():
                raise ValueError('NACOS_SERVER_ADDR is required')
            if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._-]{0,127}', self.agent_service_id):
                raise ValueError('AI_AGENT_SERVICE_ID is invalid')
            if not self.nacos_group.strip() or '@@' in self.nacos_group:
                raise ValueError('NACOS_GROUP is invalid')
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
        if not 1 <= self.llm_provider_max_concurrent <= 128:
            raise ValueError('LLM_PROVIDER_MAX_CONCURRENT must be between 1 and 128')
        if not re.fullmatch(r'[A-Za-z0-9:_-]{1,128}', self.llm_quota_scope):
            raise ValueError('LLM_QUOTA_SCOPE is invalid')
        if self.llm_quota_redis_url:
            quota = urlsplit(self.llm_quota_redis_url)
            if quota.scheme not in {'redis', 'rediss'} or not quota.hostname:
                raise ValueError('LLM_QUOTA_REDIS_URL must be a private Redis URL')

    @classmethod
    def from_env(cls) -> "Settings":
        if _boolean_env('NACOS_ENABLED', False) and not os.getenv('LLM_QUOTA_REDIS_URL', '').strip():
            raise ValueError('LLM_QUOTA_REDIS_URL is required in discovery mode to preserve the shared provider quota')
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
            coach_ollama_cloud=os.getenv('AGENT_COACH_OLLAMA_CLOUD', '').lower() == 'true',
            coach_local_free=os.getenv('AGENT_COACH_LOCAL_FREE', '').lower() == 'true',
            coach_max_concurrent_requests=int(os.getenv('AGENT_COACH_MAX_CONCURRENT_REQUESTS', '1')),
            host=os.getenv("AGENT_HOST", "127.0.0.1"),
            port=int(os.getenv("AGENT_PORT", "8001")),
            agent_api_token=os.getenv("AGENT_API_TOKEN", ""),
            llm_base_url=os.getenv("LLM_BASE_URL", ""),
            llm_api_key=os.getenv("LLM_API_KEY", ""),
            llm_model=os.getenv("LLM_MODEL", "gpt-5.1"),
            llm_timeout_seconds=float(os.getenv("LLM_TIMEOUT_SECONDS", "60")),
            llm_max_response_bytes=int(os.getenv("LLM_MAX_RESPONSE_BYTES", "1048576")),
            llm_structured_output=_boolean_env("LLM_STRUCTURED_OUTPUT", True),
            llm_problem_reasoning_effort=os.getenv("LLM_PROBLEM_REASONING_EFFORT", "").strip(),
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
            llm_health_min_interval_seconds=int(os.getenv('LLM_HEALTH_MIN_INTERVAL_SECONDS', '60')),
            rag_enabled=_boolean_env('RAG_ENABLED', False),
            rag_sync_on_start=_boolean_env('RAG_SYNC_ON_START', False),
            milvus_uri=os.getenv('MILVUS_URI', ''),
            milvus_token=os.getenv('MILVUS_TOKEN', ''),
            milvus_collection=os.getenv('MILVUS_COLLECTION', 'codingstar_test_knowledge_v1'),
            milvus_timeout_seconds=float(os.getenv('MILVUS_TIMEOUT_SECONDS', '3')),
            rag_top_k=int(os.getenv('RAG_TOP_K', '4')),
            rag_max_context_chars=int(os.getenv('RAG_MAX_CONTEXT_CHARS', '6000')),
            knowledge_dir=os.getenv('KNOWLEDGE_DIR', cls.knowledge_dir),
            nacos_enabled=_boolean_env('NACOS_ENABLED', False),
            nacos_server_addr=os.getenv('NACOS_SERVER_ADDR', cls.nacos_server_addr),
            nacos_namespace=os.getenv('NACOS_NAMESPACE', cls.nacos_namespace),
            nacos_group=os.getenv('NACOS_GROUP', cls.nacos_group),
            nacos_username=os.getenv('NACOS_USERNAME', ''),
            nacos_password=os.getenv('NACOS_PASSWORD', ''),
            agent_service_id=os.getenv('AI_AGENT_SERVICE_ID', cls.agent_service_id),
            advertised_ip=os.getenv('AGENT_ADVERTISED_IP', os.getenv('SERVICE_IP', '')),
            nacos_runtime_dir=os.getenv('NACOS_RUNTIME_DIR', cls.nacos_runtime_dir),
            nacos_startup_timeout_seconds=float(os.getenv('NACOS_STARTUP_TIMEOUT_SECONDS', '20')),
            shutdown_grace_seconds=float(os.getenv('AGENT_SHUTDOWN_GRACE_SECONDS', '30')),
            stop_file=os.getenv('AGENT_STOP_FILE', ''),
            problem_answer_log_dir=os.getenv("PROBLEM_ANSWER_LOG_DIR", "").strip(),
            llm_quota_redis_url=os.getenv('LLM_QUOTA_REDIS_URL', ''),
            llm_quota_scope=os.getenv('LLM_QUOTA_SCOPE', cls.llm_quota_scope),
            llm_provider_max_concurrent=int(os.getenv('LLM_PROVIDER_MAX_CONCURRENT', '4')),
        )
