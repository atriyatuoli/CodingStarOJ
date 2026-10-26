"""Replay the pre-gateway API on disposable data; the Agent fixture never calls a model."""

import argparse
import http.cookiejar
import http.server
import json
import os
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timedelta


def workflow_meta():
    stages = ("planner", "generator", "reviewer")
    return {
        "prompt": "workflow-v1: planner/generator/local-validator/reviewer/repair",
        "promptTokens": 6,
        "completionTokens": 9,
        "durationMs": 12,
        "workflow": {
            "version": "multi-role-v1", "status": "COMPLETED",
            "maxRepairRounds": 2, "repairRounds": 0,
            "maxStageCalls": 7, "stageCalls": 3,
            "maxModelCalls": 7, "modelCalls": 3,
            "stageCallCounts": {"planner": 1, "generator": 1, "reviewer": 1, "repair": 0},
            "promptVersions": {
                "planner": "planner-v1", "generator": "generator-v1",
                "reviewer": "reviewer-v3", "repair": "repair-v2",
            },
            "attempts": [
                {"stage": stage, "kind": "PRIMARY", "outcome": "HTTP_2XX", "httpStatus": 200}
                for stage in stages
            ],
            "generatedCount": 1, "localAcceptedCount": 1,
            "reviewedCount": 1, "approvedCount": 1, "rejectedCount": 0,
            "rejectionReasons": {}, "truncated": False,
            "deadlineReached": False, "callLimitReached": False, "workflowFailure": None,
        },
    }


class AgentFixture(http.server.BaseHTTPRequestHandler):
    def log_message(self, *_args):
        pass

    def do_POST(self):
        if self.headers.get("X-Agent-Token") != self.server.agent_token:
            self.send_error(403)
            return
        self.rfile.read(int(self.headers.get("Content-Length", "0")))
        if self.path == "/v1/input-spec/extract":
            token = {"type": "INT", "min": -1000000000, "max": 1000000000}
            body = {
                "inputSpec": {
                    "lines": [{"repeat": "1", "tokens": [token, token]}],
                    "maxTotalTokens": 2, "maxBytes": 65536, "semanticRules": [],
                },
                "assumptions": [],
            }
        elif self.path == "/v1/test-cases/generate":
            body = {
                "testCases": [{
                    "category": "NORMAL", "inputData": "7 8\n",
                    "explanation": "Controlled compatibility fixture", "coveredRisks": ["SIGNED_SUM"],
                }],
                "_meta": workflow_meta(),
            }
        else:
            self.send_error(404)
            return
        encoded = json.dumps(body).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(encoded)))
        self.end_headers()
        self.wfile.write(encoded)


def agent_server(port, token):
    server = http.server.ThreadingHTTPServer(("127.0.0.1", port), AgentFixture)
    server.agent_token = token
    return server


def verify_api(base_url, teacher_password, student_password):
    """Creates a candidate, test case, contest and submissions in the selected test application."""
    def client():
        cookies = http.cookiejar.CookieJar()
        return urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies)), cookies

    def request(caller, path, body=None, expected=200):
        statuses = (expected,) if isinstance(expected, int) else expected
        encoded = None if body is None else json.dumps(body).encode("utf-8")
        headers = {"Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4())}
        if body is not None:
            csrf = request(caller, "/api/auth/csrf")
            headers[csrf["headerName"]] = csrf["token"]
        http_request = urllib.request.Request(
            base_url.rstrip("/") + path, data=encoded,
            headers=headers,
        )
        try:
            response = caller.open(http_request, timeout=30)
        except urllib.error.HTTPError as error:
            if error.code not in statuses:
                raise RuntimeError(f"HTTP {error.code} at {path}") from None
            response = error
        with response:
            payload = json.load(response)
            expected_code = response.status if response.status >= 400 else 200
            if response.status not in statuses or payload.get("code") != expected_code:
                raise RuntimeError("Unexpected API result at " + path)
            return payload.get("data")

    def poll(caller, path, terminal_states, field="status"):
        deadline = time.monotonic() + 180
        while time.monotonic() < deadline:
            value = request(caller, path)
            if value[field] in terminal_states:
                return value
            time.sleep(0.3)
        raise RuntimeError("Deadline exceeded at " + path)

    def coordinated(caller, accepted):
        operation = accepted.get("operation")
        if operation:
            receipt = poll(caller, "/api/admin/contests/" + str(accepted["contestId"])
                           + "/operations/" + operation["operationId"], {"APPLIED", "FAILED"}, field="state")
            if receipt["state"] != "APPLIED":
                raise RuntimeError("Contest coordination failed: " + str(receipt.get("error")))
        return accepted

    passed = []

    def check(name, condition):
        if not condition:
            raise RuntimeError("Failed check: " + name)
        passed.append(name)
        print(json.dumps({"passed": name}), flush=True)

    teacher, _ = client()
    student, student_cookies = client()
    with teacher.open(base_url.rstrip("/") + "/v3/api-docs", timeout=30) as response:
        check("openapi_3_0_1", json.load(response)["openapi"] == "3.0.1")
    request(teacher, "/api/auth/login", {"username": "teacher", "password": teacher_password})
    current_user = request(student, "/api/auth/login", {"username": "student", "password": student_password})
    check("cookie_login_and_current_user", request(student, "/api/auth/me")["userId"] == current_user["userId"])
    session_cookie = next((cookie for cookie in student_cookies if cookie.name == "JSESSIONID"), None)
    check("session_cookie_attributes", session_cookie is not None and session_cookie.path == "/"
          and session_cookie.has_nonstandard_attr("HttpOnly")
          and session_cookie.get_nonstandard_attr("SameSite") == "Lax")
    problem = request(student, "/api/problems/a-plus-b")
    check("published_problem_query", bool(problem))
    problem_page = request(student, "/api/problems")
    check("cached_problem_responses", request(student, "/api/problems/a-plus-b") == problem
          and request(student, "/api/problems") == problem_page)
    request(student, "/api/submissions", {
        "problemId": "a-plus-b", "language": "UNSUPPORTED", "sourceCode": "int main() {}",
    }, expected=400)
    request(student, "/api/submissions", {
        "problemId": "a-plus-b", "language": "CPP17", "sourceCode": "",
    }, expected=400)
    request(student, "/api/submissions/not-a-number", expected=400)
    check("input_validation_and_bad_request_envelope", True)

    def submit(language, source, contest_id=None):
        submission = request(student, "/api/submissions", {
            "problemId": "a-plus-b", "language": language, "sourceCode": source, "contestId": contest_id,
        }, expected=202)
        return poll(student, "/api/submissions/" + str(submission["submissionId"]), {"FINISHED", "FAILED"})

    cpp = "#include <iostream>\nint main(){long long a,b;std::cin>>a>>b;std::cout<<a+b<<std::endl;}\n"
    check("ordinary_cpp17_submission_accepted", submit("CPP17", cpp)["verdict"] == "ACCEPTED")

    generation = request(teacher, "/api/problems/a-plus-b/test-case-generations", {
        "caseCount": 1, "strategy": "BALANCED", "categories": ["NORMAL"], "avoidExistingCases": True, "seed": 7,
    }, expected=202)
    generation_path = "/api/test-case-generations/" + generation["generationId"]
    generated = poll(teacher, generation_path, {"SUCCEEDED", "PARTIAL_SUCCESS", "FAILED"})
    check("ai_candidate_generated_with_http_fixture", generated["status"] == "SUCCEEDED" and generated["validCount"] == 1)
    candidate = {"candidateIds": [generated["candidates"][0]["candidateId"]]}
    request(teacher, generation_path + "/save-draft", candidate)
    check("teacher_review_and_promote", bool(request(teacher, generation_path + "/promote", {
        **candidate, "confirmReviewed": True,
    })))

    now = datetime.now().replace(microsecond=0)
    contest = request(teacher, "/api/admin/contests", {
        "title": "Framework isolated smoke", "description": "Disposable compatibility verification",
        "scoringMode": "ICPC", "startAt": (now + timedelta(seconds=30)).isoformat(),
        "endAt": (now + timedelta(hours=1)).isoformat(),
        "registrationStartAt": (now - timedelta(hours=1)).isoformat(),
        "registrationEndAt": (now + timedelta(minutes=30)).isoformat(),
        "problems": [{"problemKey": "a-plus-b", "score": 100}],
    }, expected=(201, 202))
    coordinated(teacher, contest)
    contest_path = "/api/contests/" + str(contest["contestId"])
    coordinated(teacher, request(teacher, "/api/admin/contests/" + str(contest["contestId"]) + "/publish", {}, expected=(200, 202)))
    request(student, contest_path + "/registration", {})
    poll(student, contest_path, {"RUNNING"}, field="phase")
    java = ("import java.util.Scanner; public class Main { public static void main(String[] args) { "
            "Scanner s=new Scanner(System.in); System.out.println(s.nextLong()+s.nextLong()); } }")
    check("contest_java21_submission_accepted", submit("JAVA21", java, contest["contestId"])["verdict"] == "ACCEPTED")
    check("contest_leaderboard_query", bool(request(student, contest_path + "/leaderboard")))
    request(student, "/api/auth/logout", {})
    check("logout", request(student, "/api/auth/me", expected=401) is None)
    return passed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    serve = commands.add_parser("serve-agent", help="Serve a deterministic A+B Agent fixture on loopback")
    serve.add_argument("--port", type=int, default=18001)
    verify = commands.add_parser("verify-api", help="Write fixtures only to an application using a disposable database")
    verify.add_argument("--base-url", default="http://127.0.0.1:18080")
    args = parser.parse_args()
    if args.command == "serve-agent":
        with agent_server(args.port, os.environ["AI_AGENT_TOKEN"]) as server:
            server.serve_forever()
    else:
        checks = verify_api(args.base_url, os.environ["SMOKE_TEACHER_PASSWORD"], os.environ["SMOKE_STUDENT_PASSWORD"])
        print(json.dumps({"status": "passed", "checks": checks, "ai": "controlled HTTP fixture"}))


if __name__ == "__main__":
    main()
