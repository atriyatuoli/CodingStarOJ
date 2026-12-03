import asyncio
from dataclasses import replace
import json
from threading import Event
from pathlib import Path
import tempfile
import unittest
from unittest.mock import AsyncMock, patch
from urllib import error, request

from codingstar_agent.runtime import run_agent
from codingstar_agent.server import AgentServer
from test_llm_client import settings


class AgentRuntimeTests(unittest.IsolatedAsyncioTestCase):
    async def test_private_stop_file_shuts_down_a_background_instance(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            stop_file = Path(directory) / 'instance.stop'
            configured = replace(settings(), agent_api_token='runtime-test-token', stop_file=str(stop_file))
            server = AgentServer(('127.0.0.1', 0), configured)
            task = asyncio.create_task(run_agent(server, Event()))
            await asyncio.sleep(0)
            stop_file.touch()
            await asyncio.wait_for(task, 2)
            self.assertFalse(server.ready)

    async def test_readiness_waits_for_registration_and_stop_deregisters_without_model_calls(self) -> None:
        registration_started = asyncio.Event()
        allow_registration = asyncio.Event()
        deregistration_started = asyncio.Event()
        allow_deregistration = asyncio.Event()
        sdk = AsyncMock()

        async def register(instance):
            self.assertEqual((instance.service_name, instance.ip), ('oj-agent', '127.0.0.1'))
            registration_started.set()
            await allow_registration.wait()
            return True

        async def deregister(_):
            deregistration_started.set()
            await allow_deregistration.wait()
            return True

        sdk.register_instance.side_effect = register
        sdk.deregister_instance.side_effect = deregister
        sdk.server_health.return_value = True
        configured = replace(settings(), nacos_enabled=True, advertised_ip='127.0.0.1',
                             agent_api_token='runtime-test-token', shutdown_grace_seconds=0.1)
        server = AgentServer(('127.0.0.1', 0), configured,
                             check_ai=lambda: self.fail('A cheap probe must never call a model'))
        stop = Event()

        def get(path):
            try:
                response = request.urlopen(f'http://127.0.0.1:{server.server_port}' + path, timeout=2)
            except error.HTTPError as response:
                return response.code, json.load(response)
            with response:
                return response.status, json.load(response)

        with patch('v2.nacos.NacosNamingService.create_naming_service', return_value=sdk):
            task = asyncio.create_task(run_agent(server, stop))
            try:
                await asyncio.wait_for(registration_started.wait(), 5)
                self.assertEqual((await asyncio.to_thread(get, '/ready'))[0], 503)
                self.assertEqual((await asyncio.to_thread(get, '/health'))[0], 200)
                allow_registration.set()
                for _ in range(20):
                    status, body = await asyncio.to_thread(get, '/ready')
                    if status == 200:
                        break
                    await asyncio.sleep(0.01)
                self.assertEqual(body, {'status': 'ok', 'ready': True})
                stop.set()
                await asyncio.wait_for(deregistration_started.wait(), 2)
                self.assertEqual((await asyncio.to_thread(get, '/ready'))[0], 503)
                allow_deregistration.set()
                await asyncio.wait_for(task, 3)
            finally:
                allow_registration.set()
                allow_deregistration.set()
                stop.set()
                await asyncio.wait_for(task, 3)
        sdk.shutdown.assert_awaited_once()
