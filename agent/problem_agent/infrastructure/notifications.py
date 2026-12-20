"""Redis carries only wakeups. MySQL owns ordering, replay and authorization."""
import asyncio
from contextlib import asynccontextmanager

from redis.asyncio import Redis
from redis.exceptions import RedisError


class Notifications:
    def __init__(self, settings):
        self.redis = Redis.from_url(settings.redis_url, socket_connect_timeout=1, socket_timeout=3)
        self.prefix = settings.namespace + ":events:"

    async def publish(self, task_id, sequence):
        try:
            async with asyncio.timeout(2):
                await self.redis.publish(self.prefix + task_id, str(sequence))
        except (RedisError, OSError):
            # Already committed. Subscribers also poll for missed notifications.
            pass

    @asynccontextmanager
    async def subscribe(self, task_id):
        async with self.redis.pubsub() as channel:
            try:
                async with asyncio.timeout(2):
                    await channel.subscribe(self.prefix + task_id)
            except (RedisError, OSError):
                yield None
                return
            yield channel

    async def wait(self, channel):
        if channel is not None:
            try:
                async with asyncio.timeout(3):
                    await channel.get_message(ignore_subscribe_messages=True, timeout=2)
                return
            except (RedisError, OSError):
                pass
        await asyncio.sleep(2)
