"""Provision two original teaching exercises on a local, isolated OJ via teacher APIs."""
from getpass import getpass
from http.cookiejar import CookieJar
import json
from pathlib import Path
import sys
from urllib.request import HTTPCookieProcessor, Request, build_opener
from uuid import uuid4

from practice_programs import PYTHON, PY_SOLUTIONS

QUEUE = """from collections import deque
n = int(input())
line = deque()
for value in map(int, input().split()):
    if value:
        line.append(value)
    elif line:
        line.popleft()
print(line[0] if line else -1)
"""
CASES = [('6\n1 3 1 1 4 1', '1'), ('2\n9 9', '1'), ('5\n7 8 8 7 9', '3'), ('7\n8 3 6 3 3 5 3', '1'),
         ('5\n6 6 2 8 2', '2'), ('3\n1000000000 1000000000 1000000000', '1')]
QUEUE_CASES = [('2\n0 0', '-1'), ('3\n3 0 0', '-1'), ('5\n0 9 3 0 4', '3'), ('1\n7', '7')]
BASE = 'http://127.0.0.1:8080/api'
client = build_opener(HTTPCookieProcessor(CookieJar()))


def call(path, payload=None):
    request = Request(BASE + path)
    if payload is not None:
        csrf = call('/auth/csrf')
        request.add_header(csrf['headerName'], csrf['token'])
        request.add_header('Content-Type', 'application/json')
        request.data = json.dumps(payload).encode()
    with client.open(request, timeout=180) as response:
        envelope = json.load(response)
        if envelope.get('code') != 200:
            raise RuntimeError(path, envelope.get('message'))
        return envelope['data']


def create(name, material):
    problem = call('/admin/problems', {
        **material, 'statementFormat': 'MARKDOWN', 'description': material['statementContent'],
        'inputDescription': '第一行输入 n，第二行输入 n 个整数。',
        'outputDescription': '输出一个整数。', 'constraints': '见题面',
        'timeLimitMs': 2000, 'memoryLimitMb': 256,
        'supportedLanguages': ['C17', 'CPP17', 'JAVA21', 'PYTHON3'],
    })
    key = problem['id']
    print('Created', key, material['title'], flush=True)
    tests, solution = (CASES, PYTHON + PY_SOLUTIONS[2]) if name == 'distance' else (QUEUE_CASES, QUEUE)
    for text, answer in tests:
        if text == material['sampleInput']:
            continue
        call(f'/admin/problems/{key}/test-cases', {
            'operationId': str(uuid4()), 'inputData': text, 'expectedOutput': answer,
        })
    call(f'/problems/{key}/solutions', {
        'operationId': str(uuid4()), 'language': 'PYTHON3', 'sourceCode': solution,
    })
    current = call(f'/admin/problems/{key}')
    if not current['referenceReady'] or current['statementContent'] != material['statementContent']:
        raise RuntimeError('Review publication in teacher console', key)
    print('Ready', key)


if __name__ == '__main__':
    if sys.argv[1:] != ['--create']:
        sys.exit('Use --create once on an isolated local OJ. This publishes two new problems.')
    teacher = call('/auth/login', {'username': input('Teacher username: '), 'password': getpass()})
    if teacher['role'] != 'TEACHER':
        sys.exit('Teacher account required')
    source = Path(__file__).parents[1] / 'src/components/problem/practices.json'
    for exercise, item in json.loads(source.read_text(encoding='utf-8')).items():
        create(exercise, item)
