"""Test the local pilot gateway with disposable accounts and P00002.

Supply SMOKE_STUDENT_PASSWORD, SMOKE_TEACHER_PASSWORD and SMOKE_OUTSIDER_PASSWORD.
Use --local-demo --register-outsider once to create coachOutsider on a new
fixture. Subsequent runs only need --local-demo. No coaching turn is sent.
"""
import argparse
import http.cookiejar
import json
import os
import urllib.error
import urllib.request


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class Browser:
    def __init__(self):
        self.client = urllib.request.build_opener(
            urllib.request.ProxyHandler({}), NoRedirect(),
            urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))

    def call(self, path, expected=200, body=None, csrf=True):
        headers = {"Content-Type": "application/json"}
        if body is not None and csrf:
            token = self.call("/api/auth/csrf")
            headers[token["headerName"]] = token["token"]
        request = urllib.request.Request("http://127.0.0.1:8080" + path, headers=headers,
                                         data=None if body is None else json.dumps(body).encode())
        try:
            response = self.client.open(request, timeout=15)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            if response.status != expected:
                raise RuntimeError(f"{path} expected HTTP {expected}, got {response.status}")
            result = json.load(response)
            if result.get("code") != expected or (expected != 200 and result.get("data") is not None):
                raise RuntimeError(f"Unexpected response envelope at {path}")
            if not csrf and result.get("message") != "CSRF token missing or invalid":
                raise RuntimeError("Expected a CSRF rejection")
            return result.get("data")


def verify(passwords, register_outsider):
    preview = "/api/coach/chat/preview?problemKey=P00002"
    Browser().call(preview, 401)
    checks = {"anonymousPreview": 401}
    for name, role, status in (("student", "STUDENT", 200), ("teacher", "TEACHER", 403),
                               ("coachOutsider", "STUDENT", 403)):
        browser = Browser()
        credentials = {"username": name, "password": passwords[name]}
        if name == "coachOutsider" and register_outsider:
            user = browser.call("/api/auth/register", body={**credentials, "role": role})
        else:
            user = browser.call("/api/auth/login", body=credentials)
        try:
            if user.get("username") != name or user.get("role") != role:
                raise RuntimeError("Unexpected demo identity")
            data = browser.call(preview, status)
            checks[name + "Preview"] = status
            if name == "student":
                if not data.get("statement") or not data.get("providerDisclosure") or data.get("sourceCode"):
                    raise RuntimeError("Unexpected practice preview")
                # Explicitly withhold consent even if CSRF protection regresses.
                browser.call("/api/coach/chat", 403, body={"problemKey": "P00002", "consent": False}, csrf=False)
                checks["missingCsrf"] = 403
            if role == "STUDENT":
                browser.call("/api/admin/coach/evaluations", 403)
                checks[name + "Evaluations"] = 403
        finally:
            browser.call("/api/auth/logout", body={})
    return checks


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--local-demo", action="store_true", required=True,
                        help="confirm that port 8080 serves the isolated demo database")
    parser.add_argument("--register-outsider", action="store_true")
    args = parser.parse_args()
    passwords = dict(student=os.environ["SMOKE_STUDENT_PASSWORD"],
                     teacher=os.environ["SMOKE_TEACHER_PASSWORD"],
                     coachOutsider=os.environ["SMOKE_OUTSIDER_PASSWORD"])
    print(json.dumps(verify(passwords, args.register_outsider)))
