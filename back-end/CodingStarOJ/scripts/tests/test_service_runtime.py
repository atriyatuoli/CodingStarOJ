"""Operator CLI seam: observe actual ports and protect processes the launcher does not own."""
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time
import unittest

BACKEND = Path(__file__).resolve().parents[2]


@unittest.skipUnless(os.name == 'nt', 'Windows process-control contract')
class ServiceRuntimeTests(unittest.TestCase):
    def test_submission_facts_callers_launch_with_their_own_identity(self):
        with tempfile.TemporaryDirectory() as temporary, socket.socket() as reserved:
            directory = Path(temporary)
            reserved.bind(('127.0.0.1', 0))
            jar = directory / 'probe.jar'
            jar.touch()
            (directory / 'java.cmd').write_text('@echo %SUBMISSION_SERVICE_CALLER_ID%\n')
            environment = os.environ.copy()
            environment['PATH'] = str(directory) + os.pathsep + environment['PATH']
            environment['SUBMISSION_SERVICE_CALLER_ID'] = 'oj-core'
            env_file = directory / 'shared.env'
            for service, expected, shared in [('contest-service', 'oj-contest', True),
                                              ('problem-service', 'oj-problem', False)]:
                with self.subTest(service=service):
                    env_file.write_text('SUBMISSION_SERVICE_CALLER_ID=oj-core\n' if shared else '')
                    result = subprocess.run([shutil.which('powershell'), '-NoProfile', '-NonInteractive',
                        '-File', str(BACKEND/'scripts/run-service.ps1'), '-Service', service,
                        '-Action', 'serve', '-Port', str(reserved.getsockname()[1]),
                        '-JarPath', str(jar), '-EnvFile', str(env_file), '-RuntimeDirectory', temporary],
                        env=environment, capture_output=True, text=True, encoding='utf-8', timeout=20)
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertEqual(result.stdout.strip(), expected)

    def test_stale_pid_reused_by_an_inaccessible_system_process_is_not_treated_as_owned(self):
        with tempfile.TemporaryDirectory() as temporary, socket.socket() as reserved:
            reserved.bind(('127.0.0.1', 0))
            state = dict(pid=4, startedAt='2000-01-01T00:00:00.0000000Z', instance='old-instance')
            (Path(temporary)/'process.json').write_text(json.dumps(state), encoding='utf-8')
            result = subprocess.run([shutil.which('powershell'), '-NoProfile', '-NonInteractive',
                '-File', str(BACKEND/'scripts/run-service.ps1'), '-Service', 'gateway', '-Action', 'status',
                '-Port', str(reserved.getsockname()[1]), '-RuntimeDirectory', temporary,
                '-EnvFile', str(Path(temporary)/'absent.env')], capture_output=True,
                text=True, encoding='utf-8', timeout=20)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(json.loads(result.stdout)['process'], 'STOPPED')

    def test_filtered_logs_preserve_complete_correlation_ids_on_one_line(self):
        with tempfile.TemporaryDirectory() as temporary:
            task = 'task-71'
            line = 'http.request ' + 'x' * 180 + f' task={task} requestId=abc-123 instance=worker-1'
            (Path(temporary)/'stdout-instance.log').write_text(line + '\n', encoding='utf-8')
            result = subprocess.run([shutil.which('powershell'), '-NoProfile', '-NonInteractive',
                '-File', str(BACKEND/'scripts/run-service.ps1'), '-Service', 'submission-service',
                '-Action', 'logs', '-Task', task, '-RuntimeDirectory', temporary,
                '-EnvFile', str(Path(temporary)/'absent.env')], capture_output=True,
                text=True, encoding='utf-8', timeout=20)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(result.stdout.strip(), line)

    def test_stop_refuses_a_foreign_listener_for_java_python_and_frontend(self):
        root = BACKEND.parents[1]
        scripts = [(BACKEND/'scripts/run-service.ps1', ['-Service', 'gateway']),
                   (root/'agent/start-agent.ps1', []), (root/'front-end/run-frontend.ps1', [])]
        with tempfile.TemporaryDirectory() as temporary, socket.socket() as listener:
            listener.bind(('127.0.0.1', 0))
            listener.listen()
            port = listener.getsockname()[1]
            environment = Path(temporary)/'private.env'
            environment.write_text(f'AGENT_PORT={port}\n', encoding='utf-8')
            for script, arguments in scripts:
                with self.subTest(script=script.name):
                    args = [shutil.which('powershell'), '-NoProfile', '-NonInteractive', '-File', str(script),
                            '-Action', 'stop', '-EnvFile', str(environment), *arguments]
                    if script.name != 'start-agent.ps1': args += ['-Port', str(port), '-RuntimeDirectory', temporary]
                    result = subprocess.run(args, capture_output=True, text=True, encoding='utf-8', timeout=20)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn('Unmanaged listener', result.stderr)
                    with socket.create_connection(('127.0.0.1', port), timeout=1): pass

    def test_stopped_service_can_be_inspected_without_private_environment_or_starting_a_process(self):
        with tempfile.TemporaryDirectory() as temporary, socket.socket() as reserved:
            reserved.bind(('127.0.0.1', 0))
            port = reserved.getsockname()[1]
            result = subprocess.run([shutil.which('powershell'), '-NoProfile', '-NonInteractive',
                '-File', str(BACKEND/'scripts/run-service.ps1'),
                '-Service', 'gateway', '-Action', 'status', '-Port', str(port),
                '-EnvFile', str(Path(temporary)/'absent.env'), '-RuntimeDirectory', temporary],
                capture_output=True, text=True, encoding='utf-8', timeout=20)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            status = json.loads(result.stdout)
            self.assertEqual(status['process'], 'STOPPED')
            self.assertEqual(status['port'], port)
            self.assertIsNone(status['pid'])
            self.assertEqual(status['registration'], 'UNKNOWN')


if __name__ == '__main__':
    unittest.main()
