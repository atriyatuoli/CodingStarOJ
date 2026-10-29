"""Shared operator synchronization and rate limits; never store material or credentials."""
from __future__ import annotations

import hashlib
import json
from threading import Lock
import time
from uuid import uuid4

import redis
from redis.backoff import NoBackoff
from redis.retry import Retry

from .config import Settings


class CoordinationUnavailable(RuntimeError):
    pass


def redis_client(settings: Settings, timeout: float = 1):
    return redis.Redis.from_url(settings.llm_quota_redis_url, decode_responses=True, protocol=2,
        socket_connect_timeout=timeout, socket_timeout=timeout, retry=Retry(NoBackoff(), 0))


def knowledge_lock_key(settings: Settings) -> str:
    identity = settings.milvus_uri.rstrip('/') + '/' + settings.milvus_collection
    return 'codingstar:knowledge:sync:' + hashlib.sha256(identity.encode()).hexdigest()


def knowledge_sync_state(settings: Settings, timeout: float) -> tuple[bool, str | None]:
    with redis_client(settings, timeout) as connection:
        key = knowledge_lock_key(settings)
        owner, incomplete, revision = connection.mget(key, key + ':incomplete', key + ':revision')
        return owner is not None or incomplete is not None, revision


class KnowledgeSyncGuard:
    _RELEASE = "if redis.call('GET',KEYS[1])==ARGV[1] then return redis.call('DEL',KEYS[1]) else return 0 end"
    _ACQUIRE = """
        if redis.call('SETNX',KEYS[1],ARGV[1])==0 then return 0 end
        redis.call('SET',KEYS[2],'1')
        redis.call('INCR',KEYS[3])
        return 1
    """
    _COMPLETE = """
        if redis.call('GET',KEYS[1])~=ARGV[1] or redis.call('GET',KEYS[2])~='1' then return 0 end
        redis.call('DEL',KEYS[2])
        return redis.call('DEL',KEYS[1])
    """

    def __init__(self, settings: Settings):
        if not settings.llm_quota_redis_url:
            raise CoordinationUnavailable('Knowledge synchronization requires the shared Redis configuration')
        self.client = redis_client(settings)
        self.key = knowledge_lock_key(settings)
        self.value = json.dumps(dict(token=str(uuid4()), startedAt=int(time.time())))

    def status(self):
        try:
            raw, incomplete = self.client.mget(self.key, self.key + ':incomplete')
            return dict(json.loads(raw) if raw else {}, incomplete=bool(incomplete)) if raw or incomplete else None
        except (redis.RedisError, ValueError):
            raise CoordinationUnavailable('Knowledge synchronization state is unavailable') from None

    def release(self, token: str) -> bool:
        try:
            raw = self.client.get(self.key)
            if raw is None or json.loads(raw).get('token') != token:
                return False
            return bool(self.client.eval(self._RELEASE, 1, self.key, raw))
        except (redis.RedisError, ValueError, AttributeError):
            raise CoordinationUnavailable('Knowledge synchronization state is unavailable') from None

    def assert_owned(self) -> None:
        try:
            if (self.client.get(self.key) != self.value or self.client.pttl(self.key) != -1
                    or self.client.get(self.key + ':incomplete') != '1'):
                raise CoordinationUnavailable('Knowledge synchronization ownership was lost')
        except redis.RedisError:
            raise CoordinationUnavailable('Knowledge synchronization state is unavailable') from None

    def __enter__(self):
        try:
            # No expiry: a crashed/timed-out publisher must be reconciled before another writes.
            if not self.client.eval(self._ACQUIRE, 3, self.key, self.key + ':incomplete', self.key + ':revision', self.value):
                self.client.close()
                raise CoordinationUnavailable('Knowledge synchronization is locked; inspect sync-status')
        except redis.RedisError:
            self.client.close()
            raise CoordinationUnavailable('Knowledge synchronization state is unavailable') from None
        return self

    def __exit__(self, kind, *_):
        try:
            if kind is None and not self.client.eval(self._COMPLETE, 2, self.key, self.key + ':incomplete', self.value):
                raise CoordinationUnavailable('Knowledge synchronization ownership was lost')
            # Failure retains the lock, including when a Milvus mutation may still be running.
        except redis.RedisError:
            raise CoordinationUnavailable('Knowledge synchronization state is unavailable') from None
        finally:
            self.client.close()


class ProbeLimiter:
    def __init__(self, settings: Settings):
        self.interval = settings.llm_health_min_interval_seconds
        self.client = redis_client(settings) if settings.llm_quota_redis_url else None
        self.key = settings.llm_quota_scope + ':health-probe'
        self._lock = Lock()
        self._next = 0.0

    def close(self) -> None:
        if self.client is not None:
            self.client.close()

    def acquire(self) -> bool:
        if self.client is not None:
            try:
                return bool(self.client.set(self.key, '1', nx=True, ex=self.interval))
            except redis.RedisError:
                raise CoordinationUnavailable('Shared model probe rate limit is unavailable') from None
        # Explicit standalone debugging has a per-process limit; discovery requires shared Redis.
        with self._lock:
            now = time.monotonic()
            if now < self._next:
                return False
            self._next = now + self.interval
            return True
