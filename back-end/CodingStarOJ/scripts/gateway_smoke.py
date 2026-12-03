"""Check the gateway boundary; run business replay only against disposable data and an Agent fixture."""
import argparse
import http.cookiejar
import json
import os
import re
import urllib.error
import urllib.request

import compatibility_smoke


def verify_boundary(base_url, core_url, student_password, internal_token):
    passed = []
    cookies = http.cookiejar.CookieJar()
    caller = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies))

    def request(origin, path, expected=200, body=None, headers=None):
        encoded = None if body is None else json.dumps(body).encode()
        request_headers = {'Content-Type': 'application/json', **(headers or {})}
        if body is not None:
            csrf, _ = request(origin, '/api/auth/csrf')
            request_headers[csrf['data']['headerName']] = csrf['data']['token']
        req = urllib.request.Request(origin.rstrip('/') + path, data=encoded,
                headers=request_headers)
        try:
            response = caller.open(req, timeout=15)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            payload = json.load(response)
            if response.status != expected or payload.get('code') != expected:
                raise RuntimeError('Unexpected gateway boundary result at ' + path)
            correlation = response.headers.get('X-Request-Id', '')
            if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._-]{0,63}', correlation):
                raise RuntimeError('Missing or invalid request correlation at ' + path)
            return payload, correlation

    def check(name, condition=True):
        if not condition:
            raise RuntimeError('Failed gateway check: ' + name)
        passed.append(name)
        print(json.dumps({'passed': name}), flush=True)

    spoofed = {'X-User-Id': '1', 'X-User-Role': 'TEACHER',
               'X-Internal-Caller': 'oj-core', 'X-Internal-Token': internal_token,
               'X-Judge-Token': internal_token, 'X-Request-Id': 'gateway-live-42'}
    health, request_id = request(base_url, '/api/health', headers=spoofed)
    check('gateway_correlation_and_anonymous_identity', request_id == 'gateway-live-42'
          and health['data']['status'] == 'UP' and health['data'].get('remoteHost') is None)
    request(base_url, '/api/auth/me', expected=401, headers=spoofed)
    check('forged_user_and_internal_headers_cannot_log_in')
    for path in ('/internal/v1/health', '/api/internal/v1/health', '/api/%69nternal/v1/health',
                 '/api/internal;v=1/v1/health', '/api;v=1/internal/v1/health',
                 '/api/public/../internal/v1/health', '/oj-core/internal/v1/health', '/oj-judge/health'):
        request(base_url, path, expected=404, headers=spoofed)
    check('internal_and_service_name_routes_are_not_public')
    request(core_url, '/internal/v1/probe', expected=401)
    request(core_url, '/internal/v1/probe', expected=401,
            headers={'X-Internal-Caller': 'unregistered-caller', 'X-Internal-Token': internal_token})
    request(core_url, '/internal/v1/probe', expected=404,
            headers={'X-Internal-Caller': 'oj-core', 'X-Internal-Token': internal_token})
    check('direct_core_internal_credentials_are_required_and_caller_bound')
    request(base_url, '/api/auth/login', body={'username': 'student', 'password': student_password})
    request(base_url, '/api/auth/me', headers=spoofed)
    denied, _ = request(base_url, '/api/admin/contests', expected=404, body={}, headers=spoofed)
    check('student_session_cannot_be_promoted_by_forged_headers', denied['message'] == 'CONTEST_NOT_FOUND')
    _, generated_id = request(base_url, '/api/health', headers={'X-Request-Id': 'unsafe id with spaces'})
    check('unsafe_correlation_is_replaced', re.fullmatch('[0-9a-f-]{36}', generated_id) is not None)
    request(base_url, '/api/auth/logout', body={})
    return passed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base-url', default='http://127.0.0.1:18080')
    parser.add_argument('--core-url', default='http://127.0.0.1:18082')
    parser.add_argument('--replay-business', action='store_true',
                        help='Create submissions, a competition and AI fixtures in a disposable database')
    args = parser.parse_args()
    checks = verify_boundary(args.base_url, args.core_url, os.environ['SMOKE_STUDENT_PASSWORD'],
                             os.environ['INTERNAL_CORE_TOKEN'])
    if args.replay_business:
        checks.extend(compatibility_smoke.verify_api(args.base_url,
            os.environ['SMOKE_TEACHER_PASSWORD'], os.environ['SMOKE_STUDENT_PASSWORD']))
    print(json.dumps({'status': 'passed', 'checks': checks}))


if __name__ == '__main__':
    main()
