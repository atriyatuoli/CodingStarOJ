"""A shared provider quota. Unknown calls retain permits until an operator reconciles them."""
from __future__ import annotations

import argparse
import json
import logging
import time
from uuid import uuid4

import redis
from redis.backoff import NoBackoff
from redis.retry import Retry

from .config import Settings


class ProviderCapacityError(RuntimeError):
    pass


class ProviderQuotaUnavailable(RuntimeError):
    pass


class ProviderQuota:
    _ACQUIRE = """
        local limit=redis.call('HGET',KEYS[1],'_limit')
        if not limit or limit~=ARGV[1] then return -1 end
        if redis.call('PTTL',KEYS[1])>=0 then return -1 end
        if redis.call('HEXISTS',KEYS[1],ARGV[2])==1 then return 1 end
        if redis.call('HLEN',KEYS[1])-1>=tonumber(ARGV[1]) then return 0 end
        redis.call('HSET',KEYS[1],ARGV[2],ARGV[3])
        return 1
    """

    def __init__(self, settings: Settings) -> None:
        self.key = settings.llm_quota_scope
        self.limit = settings.llm_provider_max_concurrent
        self.client = redis.Redis.from_url(settings.llm_quota_redis_url, decode_responses=True, protocol=2,
            socket_connect_timeout=1, socket_timeout=1, retry=Retry(NoBackoff(), 0))

    def acquire(self, invocation) -> str:
        token = str(uuid4())
        value = json.dumps(dict(state='OWNED', since=int(time.time()),
            task=invocation.headers.get('X-AI-Task') if invocation else None,
            attempt=invocation.headers.get('X-AI-Attempt') if invocation else None,
            request=invocation.headers.get('X-AI-Request') if invocation else None))
        try:
            accepted = self.client.eval(self._ACQUIRE, 1, self.key, str(self.limit), token, value)
        except redis.RedisError:
            raise ProviderQuotaUnavailable('Shared provider quota is unavailable; no model request was sent') from None
        if accepted == 0:
            raise ProviderCapacityError('Shared provider quota is full')
        if accepted != 1:
            raise ProviderQuotaUnavailable('Shared provider quota configuration disagrees; no model request was sent')
        return token

    def initialize(self, confirm_idle: bool) -> None:
        if not confirm_idle:
            raise ValueError('Confirm the provider has no in-flight requests before initializing its quota')
        result = self.client.eval("""
            if redis.call('HLEN',KEYS[1])>1 then return 0 end
            redis.call('HSET',KEYS[1],'_limit',ARGV[1])
            redis.call('PERSIST',KEYS[1])
            return 1
        """, 1, self.key, str(self.limit))
        if result != 1:
            raise ValueError('Reconcile existing provider permits before initializing its quota')

    def finish(self, token: str, confirmed: bool) -> None:
        try:
            if confirmed:
                self.client.hdel(self.key, token)
            else:
                raw = self.client.hget(self.key, token)
                if raw:
                    value = json.loads(raw)
                    value['state'] = 'UNCERTAIN'
                    self.client.hset(self.key, token, json.dumps(value))
        except (redis.RedisError, ValueError):
            # Never free a possibly running provider request based on a local timeout.
            logging.getLogger(__name__).warning('Provider permit retained; operator reconciliation may be required')


def main() -> None:
    parser = argparse.ArgumentParser(description='Inspect provider permits; releases require confirmed remote completion')
    parser.add_argument('action', choices=['list', 'release', 'init'])
    parser.add_argument('--permit')
    parser.add_argument('--confirm-provider-finished', action='store_true')
    parser.add_argument('--confirm-provider-idle', action='store_true')
    args = parser.parse_args()
    quota = ProviderQuota(Settings.from_env())
    if args.action == 'list':
        print(json.dumps({key: json.loads(value) for key, value in quota.client.hgetall(quota.key).items() if key != '_limit'}))
    elif args.action == 'init':
        quota.initialize(args.confirm_provider_idle)
        print(json.dumps(dict(initialized=True, limit=quota.limit)))
    else:
        if not args.permit or not args.confirm_provider_finished:
            parser.error('release requires --permit and --confirm-provider-finished')
        print(json.dumps(dict(released=bool(quota.client.hdel(quota.key, args.permit)))))


if __name__ == '__main__':
    main()
