"""Own the HTTP listener and official Naming SDK on one long-lived asyncio loop."""
from __future__ import annotations

import asyncio
import logging
from pathlib import Path
from threading import Event, Thread

from .server import AgentServer


class AgentDrainTimeout(RuntimeError):
    """SDK/listener cleanup finished, but process-owned model workers are still active."""


async def run_agent(server: AgentServer, stop: Event) -> None:
    settings = server.settings
    listener = Thread(target=lambda: server.serve_forever(poll_interval=0.2), daemon=True)
    listener.start()
    naming = None
    registration = None
    try:
        if settings.stop_file and Path(settings.stop_file).exists():
            raise RuntimeError('Agent stop file already exists; use a fresh process control file')
        if settings.nacos_enabled:
            from v2.nacos import (ClientConfigBuilder, DeregisterInstanceParam, GRPCConfig,
                                  NacosNamingService, RegisterInstanceParam)

            directory = Path(settings.nacos_runtime_dir) / str(server.server_port)
            config = (ClientConfigBuilder()
                      .server_address(settings.nacos_server_addr)
                      .namespace_id(settings.nacos_namespace)
                      .username(settings.nacos_username).password(settings.nacos_password)
                      .timeout_ms(5000).grpc_config(GRPCConfig(grpc_timeout=5000))
                      .log_level(logging.WARNING).log_dir(str(directory / 'logs'))
                      .cache_dir(str(directory / 'cache')).load_cache_at_start(False).build())
            async with asyncio.timeout(settings.nacos_startup_timeout_seconds):
                naming = await NacosNamingService.create_naming_service(config)
                registration = dict(service_name=settings.agent_service_id, group_name=settings.nacos_group,
                                    ip=settings.advertised_ip, port=server.server_port,
                                    cluster_name='DEFAULT', ephemeral=True)
                registered = await naming.register_instance(RegisterInstanceParam(
                    **registration, metadata={'protocol': 'http', 'candidateOnly': 'true'}))
                if not registered:
                    raise RuntimeError('Nacos registration was not acknowledged')
            server.set_discovery_ready(True)
        print(f'CodingStarOJ agent ready on port {server.server_port}', flush=True)
        while not stop.is_set():
            if settings.stop_file and Path(settings.stop_file).exists():
                break
            if naming is not None:
                server.set_discovery_ready(await naming.server_health())
            await asyncio.sleep(0.2)
    finally:
        server.begin_draining()
        if naming is not None and registration is not None:
            try:
                await asyncio.wait_for(naming.deregister_instance(DeregisterInstanceParam(**registration)), 5)
            except Exception:
                print('Nacos deregistration unavailable; closing the ephemeral connection.', flush=True)
        drained = False
        try:
            drained = await asyncio.to_thread(server.wait_for_requests, settings.shutdown_grace_seconds)
            if not drained:
                print('Agent drain deadline reached; in-flight results may be uncertain.', flush=True)
        finally:
            try:
                if naming is not None:
                    await asyncio.wait_for(naming.shutdown(), 5)
            finally:
                await asyncio.to_thread(server.shutdown)
                server.server_close()
                listener.join(timeout=1)
                if not drained:
                    raise AgentDrainTimeout('Agent drain deadline exceeded')
