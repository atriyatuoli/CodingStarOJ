"""Bound a complete provider response, including a silent or slowly streamed body."""
from __future__ import annotations

import asyncio
from dataclasses import dataclass
from io import BytesIO
from urllib import error, parse

import aiohttp


@dataclass
class ProviderResponse:
    status: int
    headers: dict[str, str]
    body: bytes

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def read(self, limit: int) -> bytes:
        return self.body[:limit]


class ProviderTransport:
    def __init__(self, byte_limit: int, *, trust_env: bool = True) -> None:
        self.byte_limit = byte_limit
        self.trust_env = trust_env

    def open(self, request, timeout: float) -> ProviderResponse:
        async def exchange():
            # Each synchronous worker owns this short-lived loop/session. Neither
            # a loop-bound connection nor a cancelled reader escapes its scope.
            async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=timeout, ceil_threshold=float('inf')),
                                             trust_env=self.trust_env) as session:
                hostname = parse.urlsplit(request.full_url).hostname
                async with session.post(request.full_url, data=request.data, headers=dict(request.header_items()),
                                        server_hostname=hostname.rstrip('.') if hostname else None,
                                        allow_redirects=False) as response:
                    if response.status == 429:
                        return ProviderResponse(429, dict(response.headers), b'')
                    body = bytearray()
                    async for chunk in response.content.iter_chunked(16384):
                        if len(body) + len(chunk) > self.byte_limit:
                            raise ValueError('LLM response exceeds the configured byte limit')
                        body.extend(chunk)
                    return ProviderResponse(response.status, dict(response.headers), bytes(body))

        try:
            response = asyncio.run(exchange())
        except aiohttp.ClientError as failure:
            raise error.URLError('provider response was not confirmed') from failure
        if response.status >= 400:
            raise error.HTTPError(request.full_url, response.status, 'provider rejected the request',
                                  response.headers, BytesIO(response.body))
        return response
