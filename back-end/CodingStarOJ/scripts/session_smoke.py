"""Verify the public browser session protocol without changing business data."""
import argparse
import copy
import http.cookiejar
import json
import os
import urllib.error
import urllib.request


class Browser:
    def __init__(self, base_url, cookies=None):
        self.base_url = base_url.rstrip('/')
        self.cookies = cookies if cookies is not None else http.cookiejar.CookieJar()
        self.client = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.cookies))

    def copy(self):
        cookies = http.cookiejar.CookieJar()
        for cookie in self.cookies:
            cookies.set_cookie(copy.copy(cookie))
        return Browser(self.base_url, cookies)

    def request(self, path, body=None, *, expected=200, csrf=None, headers=None, method=None):
        request_headers = {'Content-Type': 'application/json', **(headers or {})}
        if csrf is not None:
            request_headers[csrf['headerName']] = csrf['token']
        request = urllib.request.Request(self.base_url + path,
            data=None if body is None else json.dumps(body).encode(), method=method, headers=request_headers)
        try:
            response = self.client.open(request, timeout=15)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            raw = response.read()
            if response.status != expected:
                raise RuntimeError(f'Expected HTTP {expected}, got {response.status} at {path}')
            payload = json.loads(raw)
            if payload.get('code') != expected:
                raise RuntimeError('Unexpected Result code at ' + path)
            return payload.get('data'), response.headers

    def token(self):
        return self.request('/api/auth/csrf')[0]


def verify_session(base_url, student_password):
    browser = Browser(base_url)
    checks = []
    spoofed = {'X-User-Id': '1', 'X-User-Role': 'TEACHER', 'X-Internal-Token': 'forged'}
    credentials = {'username': 'student', 'password': student_password}
    _, first_headers = browser.request('/api/auth/login', credentials, expected=403, headers=spoofed)
    checks.append('login_rejects_missing_csrf_even_with_identity_headers')
    token, headers = browser.request('/api/auth/csrf')
    cookie = headers.get('Set-Cookie', first_headers.get('Set-Cookie', ''))
    if not all(part in cookie for part in ('JSESSIONID=', 'HttpOnly', 'Path=/', 'SameSite=Lax')):
        raise RuntimeError('Session cookie contract differs from the documented local HTTP setup')
    checks.append('session_cookie_has_explicit_name_path_http_only_and_same_site')
    browser.request('/api/admin/problems', {}, csrf=token, expected=401, headers=spoofed)
    previous_id = next(cookie.value for cookie in browser.cookies if cookie.name == 'JSESSIONID')
    user, _ = browser.request('/api/auth/login', credentials, csrf=token)
    current_id = next(cookie.value for cookie in browser.cookies if cookie.name == 'JSESSIONID')
    if current_id == previous_id or user['role'] != 'STUDENT':
        raise RuntimeError('Login did not rotate the session or preserve the actual account role')
    checks.append('login_rotates_the_session_and_uses_the_real_account_role')
    browser.request('/api/auth/logout', {}, csrf=token, expected=403)
    token = browser.token()
    browser.request('/api/admin/problems', {}, csrf=token, expected=403, headers=spoofed)
    checks.append('student_cannot_gain_teacher_permissions_with_valid_csrf_and_forged_headers')
    replay = browser.copy()
    browser.request('/api/auth/logout', {}, csrf=token)
    replay.request('/api/auth/me', expected=401)
    browser.request('/api/auth/me', expected=401)
    browser.request('/api/auth/login', credentials, csrf=token, expected=403)
    browser.request('/api/auth/login', credentials, csrf=browser.token())
    browser.request('/api/auth/logout', {}, csrf=browser.token())
    checks.append('logout_revokes_replayed_cookies_and_requires_a_fresh_csrf_token')
    return checks


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base-url', default='http://127.0.0.1:8080')
    args = parser.parse_args()
    checks = verify_session(args.base_url, os.environ['SMOKE_STUDENT_PASSWORD'])
    print(json.dumps({'status': 'passed', 'checks': checks}))
