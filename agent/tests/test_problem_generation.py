from __future__ import annotations

import json
import time
import unittest
from dataclasses import replace
from unittest.mock import patch

from codingstar_agent.llm_client import InvocationBudget, LlmClient, LlmError, _HttpResult
from codingstar_agent.problem_schemas import (
    PROBLEM_KEY_REGEX,
    ProblemGenerationRequest,
    ProblemRepairRequest,
    ValidationError,
    canonical_input,
    normalize_generated_problem_key,
    normalize_problem_key_in_candidate,
    validate_correctness_evidence,
    validate_problem_draft,
    validate_review,
    validate_solution_sources,
    validate_test_cases,
)
from codingstar_agent.problem_workflow import ProblemGenerationWorkflow
from codingstar_agent.workflow import canonicalize_for_duplicate_check
from codingstar_agent.config import Settings
from codingstar_agent import draft_spec


def request_payload() -> dict:
    return {
        "request": {
            "topicHint": "interval operations with a non-trivial invariant",
            "difficulty": "MEDIUM",
            "targetLanguages": ["CPP17", "JAVA21"],
            "testCaseCount": 8,
            "additionalRequirements": "include proof and at least three boundary categories",
            "seed": 7,
        }
    }


def samples_payload() -> list[dict[str, str]]:
    return [
        {"inputData": "1\n", "outputData": "1\n"},
        {"inputData": "2\n", "outputData": "2\n"},
    ]


def draft_payload(title: str = "Interval Signal") -> dict:
    samples = samples_payload()
    return {
        "problem": {
            "problemKey": "interval-signal",
            "title": title,
            "statementFormat": "MARKDOWN",
            "statementContent": "# Interval Signal\n\nSolve the problem.",
            "description": "Given a sequence, answer interval queries.",
            "inputDescription": "The input contains integers.",
            "outputDescription": "Print the one canonical answer.",
            "outputMode": "EXACT",
            "constraints": "1 <= n <= 100",
            "sampleInput": samples[0]["inputData"],
            "sampleOutput": samples[0]["outputData"],
            "samples": samples,
            "timeLimitMs": 1000,
            "memoryLimitMb": 256,
            "supportedLanguages": ["CPP17", "JAVA21"],
            "difficulty": "MEDIUM",
            "tags": ["ALGORITHM_PREFIX_SUM"],
        },
        "inputSpec": {
            "lines": [{"repeat": "1", "tokens": [{"type": "INT", "min": 1, "max": 100}]}],
            "maxTotalTokens": 1,
            "maxBytes": 32,
            "semanticRules": [],
        },
    }


def chinese_draft_payload():
    draft = draft_payload("原样输出")
    draft["problem"].update(description="请原样输出整数 $n$。", inputDescription="一个整数 $n$。",
                            outputDescription="输出 $n$ 并换行。", constraints="$1 \\le n \\le 100$")
    return draft


def plan_payload() -> dict:
    return {
        "algorithm": "Use the invariant maintained by the interval sweep.",
        "proof": "Every update preserves the invariant and every answer follows from it.",
        "complexity": "O(n log n) time and O(n) memory.",
        "pitfalls": ["Use 64-bit arithmetic."],
    }


def evidence_payload() -> dict:
    return {
        "evidence": [{
            "type": "EXECUTABLE_ORACLE",
            "summary": "A separately maintained small-input checker enumerates all states.",
            "scope": "All inputs with n <= 8.",
            "independentFromSolutions": True,
            "executable": True,
            "limitations": ["Large inputs are covered by the proof and differential checks."],
        }]
    }


def validator_payload() -> dict:
    return {
        "language": "CPP17",
        "sourceCode": "#include <iostream>\nint main(){return 0;}\n",
        "explanation": "Checks the complete input structure and semantic bounds.",
    }


def source(language: str, role: str) -> dict:
    suffix = "primary" if role == "PRIMARY" else "independent"
    return {
        "language": language,
        "role": role,
        "sourceCode": f"// {language} {suffix}\nint main(){{return 0;}}",
        "explanation": f"{role.lower()} implementation for {language}",
    }


def primary_payload() -> dict:
    return {"solutions": [source("CPP17", "PRIMARY"), source("JAVA21", "PRIMARY")]}


def independent_payload() -> dict:
    return {"solutions": [source("CPP17", "INDEPENDENT"), source("JAVA21", "INDEPENDENT")]}


def sources_payload() -> dict:
    return {"solutions": primary_payload()["solutions"] + independent_payload()["solutions"]}


def tests_payload() -> dict:
    return {
        "testCases": [
            {"category": category, "inputData": f"{index + 3}\n", "rationale": f"case {index + 1}"}
            for index, category in enumerate([
                "MINIMUM", "MAXIMUM", "BOUNDARY", "NORMAL", "ADVERSARIAL", "RANDOM", "STRUCTURE", "BOUNDARY"
            ])
        ]
    }


def package_payload() -> dict:
    draft = draft_payload()
    return {
        "problem": draft["problem"],
        "inputSpec": draft["inputSpec"],
        "solutionPlan": plan_payload(),
        "correctnessEvidence": evidence_payload()["evidence"],
        "validator": validator_payload(),
        "solutions": sources_payload()["solutions"],
        "testCases": tests_payload()["testCases"],
    }


def repair_request_payload(targets: list[str] | None = None) -> dict:
    return {
        "request": request_payload()["request"],
        "package": package_payload(),
        "feedback": {
            "issues": ["Deterministic sandbox execution found a public sample mismatch."],
            "repairGuidance": "Recompute every sample and keep the statement explanation consistent.",
            "repairTargets": targets or ["DRAFT", "SOLUTIONS"],
        },
    }


def review_payload(approved: bool = True, targets: list[str] | None = None) -> dict:
    return {
        "approved": approved,
        "issues": [] if approved else ["sample mismatch"],
        "repairGuidance": "" if approved else "Repair only the affected fields.",
        "repairTargets": [] if approved else (targets or ["DRAFT"]),
    }


class FakeClient:
    def __init__(self, responses: list[dict]) -> None:
        self.responses = iter(responses)
        self.stages: list[str] = []
        self.payloads: list[dict] = []
        self.invoke_options: list[dict] = []

    def _role_payload(self, system_prompt, data, schema_name, schema, structured, seed):
        self.payloads.append({
            "schemaName": schema_name,
            "systemPrompt": system_prompt,
            "data": data,
        })
        return {"stage": schema_name}

    def _invoke_stage(self, stage, payload_builder, validator, budget, **kwargs):
        budget.begin_stage(stage)
        self.stages.append(stage)
        self.invoke_options.append(dict(kwargs))
        # Build the same JSON-safe role payload that the real client would send,
        # so workflow tests can assert that sensitive stage inputs are isolated.
        payload_builder(False)
        raw = next(self.responses)
        return validator(raw)

    @staticmethod
    def prompt_versions() -> dict[str, str]:
        return {}


class ProblemGenerationTests(unittest.TestCase):
    def test_syntax_lesson_rejects_range_queries_before_generating_programs(self):
        from codingstar_agent.invocation import Invocation, current_invocation
        from codingstar_agent.problem_context import difficulty_prompt, BEGINNER_PROMPT
        request = replace(ProblemGenerationRequest.from_json(request_payload()), difficulty="EASY",
                          topic_hint="帮我出一道简单的语法题", additional_requirements="")
        self.assertNotEqual(difficulty_prompt(replace(request, topic_hint="练习数组求和")), BEGINNER_PROMPT)
        good = chinese_draft_payload()
        good["problem"].update(difficulty="EASY", tags=["基础语法"])
        hard = chinese_draft_payload()
        hard["problem"].update(difficulty="EASY", title="数组区间和", tags=["数组","前缀和","语法"])
        inv = Invocation({}, time.monotonic() + 30)
        inv.sandbox_review = inv.draft_only = True
        client = FakeClient([hard, good, hard, good, plan_payload(), validator_payload(), primary_payload(),
                             independent_payload(), {"invariant":"原样输出", "scope":"全部", "limitations":[]}])
        token = current_invocation.set(inv)
        try:
            package = ProblemGenerationWorkflow(client, self.settings()).run(request)
        finally:
            current_invocation.reset(token)
        self.assertEqual(package["problem"]["title"], "原样输出")
        self.assertEqual(client.stages[:4], ["problem_draft"] * 2 + ["statement_samples"] * 2)
        self.assertIn("A+B", client.payloads[0]["systemPrompt"])
        self.assertIn("上一版超出了", client.payloads[1]["systemPrompt"])

    def test_draft_recovers_one_extra_closing_brace_without_another_call(self):
        settings = replace(self.settings(), llm_structured_output=False)
        client = LlmClient(settings)
        flow = ProblemGenerationWorkflow(client, settings)
        draft = draft_payload('Braces } inside "strings"')
        content = json.dumps(draft) + "}\n"
        response = {"choices": [{"finish_reason": "stop", "message": {"content": content}}]}
        with patch.object(client, "_send_once", return_value=_HttpResult(200, json.dumps(response).encode(), None)) as send:
            result = flow._call("problem_draft", ProblemGenerationRequest.from_json(request_payload()),
                                InvocationBudget(time.monotonic() + 30, 2, 2),
                                flow._draft_schema(), flow._validate_draft_candidate)
        self.assertEqual(result["problem"]["title"], draft["problem"]["title"])
        self.assertEqual(send.call_count, 1)

    def test_local_recovery_never_accepts_ambiguous_or_invalid_output(self):
        client = LlmClient(self.settings())
        for content, finish in [('{}{}', 'stop'), ('{}}}', 'stop'), ('{}comment', 'stop'), ('{"x":', 'stop'),
                                ('{"x":1,"x":2}}', 'stop'), ('{}}', 'length'), ('{}}', 'stop')]:
            with self.subTest(content=content, finish=finish):
                response = {"choices": [{"finish_reason": finish, "message": {"content": content}}]}
                with patch.object(client, "_send_once", return_value=_HttpResult(200, json.dumps(response).encode(), None)):
                    with self.assertRaises(LlmError):
                        client._invoke_stage("problem_draft", lambda _: {}, validate_problem_draft,
                                             InvocationBudget(time.monotonic()+20, 1, 1))

    def test_recovery_rejects_duplicate_keys_truncation_and_extra_documents_before_validation(self):
        client = LlmClient(self.settings())
        for text, finish in [('{"a":1,"a":2}}', 'stop'), ('{}}', 'length'), ('{}{}', 'stop'),
                             ('[]}', 'stop'), ('{}}}', 'stop'), ('{}}', 'content_filter')]:
            body = json.dumps({"choices": [{"finish_reason": finish, "message": {"content": text}}]}).encode()
            with self.subTest(text=text, finish=finish), self.assertRaises(LlmError):
                client._parse_chat_content(body, recovery={})

    def test_draft_evidence_uses_the_completed_programs_without_leaking_sources(self):
        from codingstar_agent.invocation import Invocation, current_invocation
        inv = Invocation({}, time.monotonic() + 45)
        inv.sandbox_review = inv.draft_only = True
        client = FakeClient([chinese_draft_payload(), chinese_draft_payload(), plan_payload(),
                             validator_payload(), primary_payload(), independent_payload(),
                             {"invariant": "前缀和满足递推关系", "scope": "全部输入", "limitations": ["不验证代码实现"]}])
        token = current_invocation.set(inv)
        try:
            package = ProblemGenerationWorkflow(client, self.settings()).run(
                ProblemGenerationRequest.from_json(request_payload()))
        finally:
            current_invocation.reset(token)
        self.assertEqual(client.stages[-1], "correctness_evidence")
        self.assertEqual(len(client.stages), 7)
        context = client.payloads[-1]["data"]
        self.assertIn("independent implementation for CPP17", json.dumps(context))
        self.assertNotIn("sourceCode", json.dumps(context))
        self.assertNotIn("statementContent", context["draft"]["problem"])
        self.assertNotIn("programs", client.payloads[-2]["data"])
        proof, check = package["correctnessEvidence"]
        self.assertEqual(proof["type"], "MATHEMATICAL_INVARIANT")
        self.assertFalse(proof["executable"])
        self.assertFalse(check["independentFromSolutions"])
        self.assertTrue(check["executable"])
        self.assertIn("INDEPENDENT", check["summary"])
        self.assertNotIn("oracle", check["summary"])

    def test_teacher_checkpoint_rebuilds_evidence_when_source_changes_but_explanation_does_not(self):
        from codingstar_agent.invocation import Invocation, current_invocation
        from codingstar_agent.checkpoint import Checkpoint
        proof = {"invariant": "根据定义递推", "scope": "所有合法输入", "limitations": []}
        def run(answers, prior=None):
            inv = Invocation({"X-AI-Task": "apg_test", "X-AI-Attempt": "1", "X-AI-Request": "test"},
                             time.monotonic() + 45)
            inv.sandbox_review = inv.draft_only = True
            inv.checkpoint = Checkpoint(prior)
            client = FakeClient(answers)
            token = current_invocation.set(inv)
            try:
                ProblemGenerationWorkflow(client, self.settings()).run(ProblemGenerationRequest.from_json(request_payload()))
                return client.stages, inv.checkpoint.snapshot()
            finally:
                current_invocation.reset(token)
        _, saved = run([chinese_draft_payload(), chinese_draft_payload(), plan_payload(),
                        validator_payload(), primary_payload(), independent_payload(), proof])
        self.assertEqual(run([], saved)[0], [])
        del saved["artifacts"]["independent_solutions"]
        changed = independent_payload()
        changed["solutions"][0]["sourceCode"] = "int main(){return 1;}"
        stages, _ = run([changed, proof], saved)
        self.assertEqual(stages, ["independent_solutions", "correctness_evidence"])

    def test_teacher_repair_cannot_replace_sandbox_outputs(self):
        from codingstar_agent.invocation import Invocation, current_invocation
        value = ProblemRepairRequest.from_json(repair_request_payload(["DRAFT"]))
        patch_data = chinese_draft_payload()
        patch_data["problem"]["samples"][0]["outputData"] = "wrong"
        patch_data["problem"]["sampleOutput"] = "wrong"
        client = FakeClient([patch_data])
        invocation = Invocation({}, time.monotonic() + 30)
        invocation.sandbox_review = True
        token = current_invocation.set(invocation)
        try:
            result = ProblemGenerationWorkflow(client, self.settings()).repair(value)
        finally:
            current_invocation.reset(token)
        self.assertEqual(result["problem"]["samples"], value.package["problem"]["samples"])
        self.assertEqual(result["problem"]["sampleOutput"], value.package["problem"]["sampleOutput"])
        self.assertEqual(result["problem"]["title"], "原样输出")

    def test_repair_only_timed_out_java_reference_and_reject_unchanged_source(self):
        from codingstar_agent.invocation import Invocation, current_invocation
        body = repair_request_payload(["SOLUTIONS"])
        focus = dict(language="JAVA21", role="PRIMARY", scope="HIDDEN", reason="TIME")
        body["feedback"]["solutionTarget"] = focus
        original = body["package"]["solutions"][1]
        replacement = {**original, "sourceCode": "public class Main { /* changed */ }"}
        client = FakeClient([{"solutions": [original]}, {"solutions": [replacement]}])
        invocation = Invocation({}, time.monotonic() + 30)
        invocation.sandbox_review = True
        token = current_invocation.set(invocation)
        try:
            result = ProblemGenerationWorkflow(client, self.settings()).repair(ProblemRepairRequest.from_json(body))
        finally:
            current_invocation.reset(token)
        self.assertEqual(client.stages, ["repair", "repair"])
        for message in client.payloads:
            self.assertIn("TIME", message["systemPrompt"])
            self.assertNotIn("testCases", message["data"]["package"])
            self.assertEqual(message["data"]["package"]["solutions"], [original])
        expected = body["package"]["solutions"].copy()
        expected[1] = replacement
        self.assertEqual(result["solutions"], expected)
        self.assertEqual(result["testCases"], body["package"]["testCases"])
        self.assertEqual(result["review"], {"pendingSandbox": True})
        for invalid in ({"language": "unknown"}, {"role": "SYSTEM"}, {"reason": "user-supplied"},
                        {"scope": "BUILD"}, {"sourceCode": "untrusted"}):
            body["feedback"]["solutionTarget"] = focus | invalid
            with self.assertRaises(ValidationError):
                ProblemRepairRequest.from_json(body)

    def test_query_layout_across_draft_and_statement(self):
        draft = draft_payload()
        token = {"type": "INT", "min": 1, "max": 100}
        spec = {"version": 3, "lines": [
            {"repeat": "1", "arrayLengthFrom": None, "tokens": [token, token]},
            {"repeat": "1", "arrayLengthFrom": "1:2", "tokens": [token]},
            {"repeat": "n", "arrayLengthFrom": None, "tokens": [token, token]},
        ], "maxTotalTokens": 500, "maxBytes": 4096, "semanticRules": ["query count equals q"]}
        draft["inputSpec"] = spec
        problem = draft["problem"]
        problem["sampleInput"] = problem["samples"][0]["inputData"] = "1 2\n3 4\n1 2\n"
        problem["samples"][1]["inputData"] = "1 3\n1 2 3\n2 3\n"
        request = ProblemGenerationRequest.from_json(request_payload())
        settings = replace(self.settings(), llm_structured_output=False)
        client = LlmClient(settings)
        workflow = ProblemGenerationWorkflow(client, settings)
        response = _HttpResult(200, json.dumps({"choices": [{"message": {"content": json.dumps(draft)}}]}).encode(), None)
        budget = InvocationBudget(time.monotonic() + 30, 2, 2)
        with patch.object(client, "_send_once", return_value=response) as send:
            result = workflow._call("problem_draft", request, budget, workflow._draft_schema(),
                                    workflow._validate_draft_candidate)
            revised = workflow._call("statement_samples", {"request": request, "draft": result},
                                     budget, workflow._draft_schema(), workflow._validate_draft_candidate)
            self.assertEqual(send.call_count, 2)
            message = send.call_args.args[0]["messages"][1]["content"]
            self.assertEqual(json.loads(message.split("\nTASK: ", 1)[0])["draft"]["inputSpec"], spec)
        self.assertEqual(result, revised)
        canonical = result["inputSpec"]
        self.assertEqual(canonical["version"], 2)
        self.assertEqual(canonical["lines"][0]["tokens"][1]["name"], "len1_2")
        self.assertEqual(canonical["lines"][1]["tokens"][0]["countRef"], "len1_2")
        self.assertEqual(canonical["semanticRules"], spec["semanticRules"])
        self.assertNotIn("name", token)
        problem["sampleInput"] = problem["samples"][0]["inputData"] = "1 2\n3\n1 2\n"
        with self.assertRaises(ValidationError):
            workflow._validate_draft_candidate(draft_spec.from_model(draft))

    def test_legacy_query_labels_only_at_model_boundary(self):
        token = {"type": "INT", "min": 1, "max": 100}
        draft = draft_payload()
        draft["inputSpec"] = {"version": 2, "lines": [
            {"repeat": "1", "tokens": [{**token, "name": "n"}]},
            {"repeat": "1", "tokens": [{**token, "countRef": "n"}]},
            {"repeat": "n", "tokens": [{**token, "name": "l"}, {**token, "name": "r"}]},
        ]}
        with self.assertRaisesRegex(ValidationError, "integer binding"):
            validate_problem_draft(draft)
        lines = draft_spec.from_model(draft)["inputSpec"]["lines"]
        self.assertEqual(lines[2]["tokens"], [token, token])
        self.assertEqual(lines[1]["tokens"][0]["countRef"], "n")
        self.assertEqual(draft["inputSpec"]["lines"][2]["tokens"][0]["name"], "l")
        draft["inputSpec"]["lines"][1]["tokens"][0]["countRef"] = "l"
        with self.assertRaises(ValidationError):
            draft_spec.from_model(draft)

    def test_counted_edge_block_allows_zero_only_when_header_does(self):
        token = {"type": "INT", "min": 1, "max": 100}
        count = {**token, "min": 0}
        head = {"repeat": "1", "arrayLengthFrom": None, "tokens": [token, count, token, token]}
        edges = {"repeat": "n", "arrayLengthFrom": None, "repeatCountFrom": "1:2", "tokens": [token] * 3}
        end = {"repeat": "1", "arrayLengthFrom": None, "tokens": [token]}
        raw = draft_payload()
        raw["inputSpec"] = {"version": 3, "lines": [head, edges, end]}
        raw["problem"]["samples"] = [{"inputData": "1 0 1 1\n1\n"}, {"inputData": "2 1 1 2\n1 2 5\n1\n"}]
        converted = draft_spec.from_model(raw)
        self.assertEqual(converted["inputSpec"]["lines"][1]["repeat"], "*")
        self.assertNotIn("repeatCountFrom", converted["inputSpec"]["lines"][1])
        validate_problem_draft(converted, inputs_only=True)
        self.assertEqual(edges["repeat"], "n")
        count["min"] = 1
        self.assertEqual(draft_spec.from_model(raw)["inputSpec"]["lines"][1]["repeat"], "n")
        with self.assertRaises(ValidationError):
            validate_problem_draft(draft_spec.from_model(raw), inputs_only=True)
        for ref in ("1:5", "2:1", "0:2", "m", True):
            edges["repeatCountFrom"] = ref
            with self.assertRaises(draft_spec.LayoutError):
                draft_spec.from_model(raw)

    def test_invalid_array_positions_do_not_weaken_validation(self):
        token = {"type": "INT", "min": 1, "max": 9}
        head = {"repeat": "1", "tokens": [token], "arrayLengthFrom": None}
        for ref in ("0:1", "1:0", "2:1", "1:2", "n", 1, "1:1\n"):
            with self.subTest(ref=ref), self.assertRaises(draft_spec.LayoutError):
                draft_spec.from_model({"inputSpec": {"version": 3, "lines": [head, {**head, "arrayLengthFrom": ref}]}})
        for bad in ({"repeat": "n"}, {"tokens": [token, token]}, {"tokens": [{**token, "name": "bad"}]}):
            with self.subTest(bad=bad), self.assertRaises(draft_spec.LayoutError):
                draft_spec.from_model({"inputSpec": {"version": 3, "lines": [
                    head, {**head, "arrayLengthFrom": "1:1", **bad}]}})

    def test_segment_expansion_is_bounded_and_rejects_extra_fields(self):
        from codingstar_agent.array_plan import expand_cases
        for part in ({"start": 0, "step": 1, "count": count} for count in (0, 200000, True, -1, "9")):
            with self.assertRaises(ValidationError):
                expand_cases([{"category": "NORMAL", "segments": [part], "rationale": "case"}], 4096, 1)
        part = {"start": 0, "step": 1, "count": 2049}
        with self.assertRaises(ValidationError):
            expand_cases([{"category": "NORMAL", "segments": [part, part], "rationale": "case"}], 4096, 1)
        with self.assertRaises(ValidationError):
            expand_cases([{"category": "NORMAL", "segments": [part], "rationale": "case",
                           "expectedOutput": "1"}], 4096, 1)

    def test_large_array_plan_is_compact_until_expansion_and_rechecked_before_review(self):
        draft = draft_payload()
        draft["inputSpec"] = {"version": 2, "maxBytes": 4000000, "maxTotalTokens": 200001,
                              "semanticRules": ["distinct mountain array"], "lines": [
            {"repeat": "1", "tokens": [{"type": "INT", "name": "n", "min": 1, "max": 200000}]},
            {"repeat": "1", "tokens": [{"type": "INT", "countRef": "n", "min": -10**9, "max": 10**9}]}]}
        problem = draft["problem"]
        problem["sampleInput"] = problem["samples"][0]["inputData"] = "1\n1\n"
        problem["samples"][1]["inputData"] = "2\n1 2\n"
        plan = tests_payload()
        for i, case in enumerate(plan["testCases"]):
            del case["inputData"]
            case["segments"] = [{"start": 10, "step": 1, "count": i + 1}]
        plan["testCases"][-1]["segments"] = [
            {"start": 0, "step": 2, "count": 2048}, {"start": 4093, "step": -2, "count": 2047}]
        client = FakeClient([draft, draft, plan_payload(), evidence_payload(), validator_payload(),
                             primary_payload(), independent_payload(), plan, review_payload()])
        workflow = ProblemGenerationWorkflow(client, self.settings())
        result = workflow.run(ProblemGenerationRequest.from_json(request_payload()))
        large = result["testCases"][-1]
        self.assertEqual(set(large), {"category", "inputData", "rationale"})
        count, line = large["inputData"].splitlines()
        self.assertEqual(count, "4095")
        numbers = list(map(int, line.split()))
        self.assertEqual(len(set(numbers)), 4095)
        self.assertEqual(numbers[2046:2050], [4092, 4094, 4093, 4091])
        self.assertLess(len(large["inputData"].encode()), 65536)
        self.assertIn("segments", client.payloads[-2]["systemPrompt"])
        reviewed = client.payloads[-1]["data"]["package"]["testCases"][-1]
        self.assertEqual(reviewed["segments"], plan["testCases"][-1]["segments"])
        self.assertNotIn("inputData", reviewed)

    def test_generator_plan_stays_compact_and_never_accepts_answers(self):
        import time
        from codingstar_agent.invocation import Invocation, current_invocation
        from codingstar_agent import generator_plan
        draft = draft_payload()
        draft["inputSpec"] = {"version": 2, "maxBytes": 4000000, "maxTotalTokens": 200001,
                              "semanticRules": [], "lines": [
            {"repeat": "1", "tokens": [{"type": "INT", "name": "n", "min": 1, "max": 200000}]},
            {"repeat": "1", "tokens": [{"type": "INT", "countRef": "n", "min": -10**9, "max": 10**9}]}]}
        problem = draft["problem"]
        problem["sampleInput"] = problem["samples"][0]["inputData"] = "1\n1\n"
        problem["samples"][1]["inputData"] = "2\n1 2\n"
        cases = tests_payload()["testCases"]
        for i, case in enumerate(cases):
            del case["inputData"]
            case["size"] = i + 1
        cases[-1]["size"] = 200000
        plan = {"testCases": {"language": "CPP17", "sourceCode": "int main(){}", "cases": cases}}
        client = FakeClient([draft, draft, plan_payload(), evidence_payload(), validator_payload(),
                             primary_payload(), independent_payload(), plan, review_payload()])
        inv = Invocation({"X-AI-Task": "apg_test"}, time.monotonic()+120)
        inv.generator = True
        token = current_invocation.set(inv)
        try:
            result = ProblemGenerationWorkflow(client, self.settings()).run(
                ProblemGenerationRequest.from_json(request_payload()))
        finally:
            current_invocation.reset(token)
        self.assertEqual(result["testCases"], plan["testCases"])
        self.assertIn("n=200000", client.payloads[-2]["systemPrompt"])
        self.assertIn("use that size exactly once", client.payloads[-2]["systemPrompt"])
        cases[0]["expectedOutput"] = "1"
        with self.assertRaises(ValidationError):
            generator_plan.validate(plan, len(cases), draft["inputSpec"])

    def test_array_width_is_bound_per_input(self):
        draft = draft_payload()
        spec = draft["inputSpec"]
        spec.update(version=2, maxTotalTokens=10, maxBytes=100)
        spec["lines"][0]["tokens"][0]["name"] = "n"
        spec["lines"].append({"repeat": "1", "tokens": [{"type": "INT", "countRef": "n"}]})
        for sizes in ((5, 1, 6, 4), (7, 1, 5, 6), (5, 3, 1, 4)):
            samples = [{"inputData": str(n) + "\n" + " ".join(["1"] * n) + "\n", "outputData": "1\n"}
                       for n in sizes]
            draft["problem"].update(samples=samples, sampleInput=samples[0]["inputData"])
            validate_problem_draft(draft)
        for bad in ("5\n1 2 3 4\n", "101\n1\n", "2\n1 x\n"):
            samples[1]["inputData"] = bad
            with self.assertRaises(ValidationError):
                validate_problem_draft(draft)
        samples[1]["inputData"] = "1\n2\n"
        spec["version"] = 3
        with self.assertRaises(ValidationError):
            validate_problem_draft(draft)
        spec["version"] = 2
        spec["lines"].reverse()
        with self.assertRaises(ValidationError):
            validate_problem_draft(draft)

    def settings(self) -> Settings:
        return Settings(
            host="127.0.0.1", port=8001, agent_api_token="x", llm_base_url="x",
            llm_api_key="x", llm_model="test", llm_timeout_seconds=5,
            llm_max_response_bytes=1024 * 1024, llm_structured_output=True,
            llm_problem_stage_timeout_seconds=123,
            llm_workflow_timeout_seconds=30, llm_workflow_max_rounds=2,
            llm_workflow_max_parallel_stages=1,
            llm_workflow_max_validation_retries=1,
        )

    def test_plain_json_draft_sends_nested_schema_on_first_call_and_retry(self) -> None:
        settings = replace(self.settings(), llm_structured_output=False)
        client = LlmClient(settings)
        workflow = ProblemGenerationWorkflow(client, settings)
        draft = draft_payload()
        flat = {**draft["problem"], "inputSpec": draft["inputSpec"]}

        def response(value):
            body = {"choices": [{"message": {"content": json.dumps(value)}}]}
            return _HttpResult(200, json.dumps(body).encode(), None)

        with patch.object(client, "_send_once", side_effect=[response(flat), response(draft)]) as send:
            result = workflow._call(
                "problem_draft", ProblemGenerationRequest.from_json(request_payload()),
                InvocationBudget(time.monotonic() + 30, 2, 2),
                workflow._draft_schema(), workflow._validate_draft_candidate,
            )
        self.assertEqual(result["problem"]["title"], draft["problem"]["title"])
        self.assertEqual(send.call_count, 2)
        for call in send.call_args_list:
            payload = call.args[0]
            self.assertNotIn("response_format", payload)
            data, task = payload["messages"][1]["content"].split("\nTASK: ", 1)
            self.assertIn("request", json.loads(data))
            schema = json.dumps(workflow._draft_schema(), ensure_ascii=False, separators=(",", ":"))
            self.assertIn(schema, task)

    def test_repeated_query_width_guidance_survives_invalid_json(self):
        settings = replace(self.settings(), llm_structured_output=False, llm_workflow_max_validation_retries=2)
        client = LlmClient(settings)
        workflow = ProblemGenerationWorkflow(client, settings)
        draft = draft_payload("untrusted-title")
        token = {"type": "INT", "min": 0, "max": 100}
        draft["inputSpec"].update(version=3, maxTotalTokens=20, lines=[
            {"repeat": "1", "arrayLengthFrom": None, "tokens": [token] * 2},
            {"repeat": "n", "arrayLengthFrom": None, "tokens": [token] * 4},
        ])
        samples = [{"inputData": "5 2\n1 1 5 3\n2 3\n"}, {"inputData": "1 1\n2 1\n"}]
        draft["problem"]["samples"] = samples
        invalid = json.dumps(draft)
        for sample in samples:
            sample["inputData"] = sample["inputData"].rstrip() + " 0 0\n"

        def response(content):
            return _HttpResult(200, json.dumps({"choices": [{"message": {"content": content}}]}).encode(), None)

        from codingstar_agent.problem_schemas import validate_problem_draft
        responses = [response(invalid), response(invalid + "}"), response(json.dumps(draft))]
        with patch.object(client, "_send_once", side_effect=responses) as send:
            workflow._call("problem_draft", ProblemGenerationRequest.from_json(request_payload()),
                           InvocationBudget(time.monotonic() + 30, 3, 3), workflow._draft_schema(True),
                           lambda raw: validate_problem_draft(raw, inputs_only=True))
        self.assertEqual(send.call_count, 3)
        for call in send.call_args_list[1:]:
            prompt = call.args[0]["messages"][1]["content"]
            self.assertIn("sample 1, line 3: expected 4 tokens, got 2", prompt)
            self.assertNotIn("untrusted-title", prompt)

    def test_four_language_generation(self) -> None:
        languages = ["CPP17", "JAVA21", "C17", "PYTHON3"]
        payload = request_payload()
        payload["request"]["targetLanguages"] = languages
        parsed = ProblemGenerationRequest.from_json(payload)
        draft = draft_payload()
        draft["problem"]["supportedLanguages"] = languages
        self.assertEqual(validate_problem_draft(draft)["problem"]["supportedLanguages"], languages)
        solutions = [source(lang, role) for lang in languages for role in ("PRIMARY", "INDEPENDENT")]
        validated = validate_solution_sources({"solutions": solutions}, parsed.target_languages)
        self.assertEqual(len(validated["solutions"]), 8)
        payload["request"]["targetLanguages"] = ["UNKNOWN"]
        with self.assertRaisesRegex(ValidationError, "unsupported language"):
            ProblemGenerationRequest.from_json(payload)

    def test_request_is_strict_and_bounded(self) -> None:
        parsed = ProblemGenerationRequest.from_json(request_payload())
        self.assertEqual(parsed.target_languages, ("CPP17", "JAVA21"))
        oversized = request_payload()
        oversized["request"]["testCaseCount"] = 7
        with self.assertRaisesRegex(ValidationError, "between 8"):
            ProblemGenerationRequest.from_json(oversized)

    def test_draft_rejects_unknown_or_official_answer_fields(self) -> None:
        value = draft_payload()
        value["problem"]["answer"] = "never trust this"
        with self.assertRaisesRegex(ValidationError, "forbidden official-answer"):
            validate_problem_draft(value)

    def test_problem_key_matches_java_contract(self) -> None:
        valid_keys = ("a", "a-plus-b", "abc123", "a1-b2-c3")
        for key in valid_keys:
            with self.subTest(key=key):
                value = draft_payload()
                value["problem"]["problemKey"] = key
                self.assertEqual(validate_problem_draft(value)["problem"]["problemKey"], key)

        invalid_keys = (
            "Bad Key With Spaces",
            "Bad-Key",
            "a_b",
            "a.b",
            "-a",
            "a-",
            "a--b",
            "a/b",
            "a b",
            "a\n-b",
        )
        for key in invalid_keys:
            with self.subTest(key=key):
                value = draft_payload()
                value["problem"]["problemKey"] = key
                with self.assertRaisesRegex(ValidationError, r"problem\.problemKey must match"):
                    validate_problem_draft(value)

        schema = ProblemGenerationWorkflow._draft_schema()
        self.assertNotIn(
            "pattern",
            schema["properties"]["problem"]["properties"]["problemKey"],
        )
        self.assertEqual(
            schema["properties"]["problem"]["properties"]["problemKey"]["type"],
            "string",
        )

    def test_role_and_retry_seeds_are_stable_but_distinct(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())

        primary_seed = ProblemGenerationWorkflow._seed_from_data(
            {"request": request}, "primary_solutions", 0
        )
        independent_seed = ProblemGenerationWorkflow._seed_from_data(
            {"request": request}, "independent_solutions", 0
        )
        retry_seed = ProblemGenerationWorkflow._seed_from_data(
            {"request": request}, "independent_solutions", 1
        )

        self.assertIsNotNone(primary_seed)
        self.assertNotEqual(primary_seed, independent_seed)
        self.assertNotEqual(independent_seed, retry_seed)
        self.assertEqual(
            independent_seed,
            ProblemGenerationWorkflow._seed_from_data(
                {"request": request}, "independent_solutions", 0
            ),
        )

        no_seed = ProblemGenerationRequest.from_json(
            {"request": {**request_payload()["request"], "seed": None}}
        )
        self.assertIsNone(ProblemGenerationWorkflow._seed_from_data(no_seed, "primary_solutions", 0))

    def test_model_problem_key_is_normalized_only_at_workflow_boundary(self) -> None:
        self.assertEqual(normalize_generated_problem_key("A + B"), "a-b")
        self.assertEqual(normalize_generated_problem_key("Bad Key With Spaces"), "bad-key-with-spaces")
        self.assertEqual(normalize_generated_problem_key("a-plus-b"), "a-plus-b")

        # A non-ASCII-only title still gets a deterministic, valid identifier.
        chinese = normalize_generated_problem_key("区间信号", "区间信号")
        self.assertRegex(chinese, PROBLEM_KEY_REGEX)
        self.assertEqual(chinese, normalize_generated_problem_key("区间信号", "区间信号"))

        candidate = draft_payload()
        candidate["problem"]["problemKey"] = "区间信号"
        normalized = normalize_problem_key_in_candidate(candidate)
        self.assertEqual(normalized["problem"]["problemKey"], "interval-signal")
        # The helper must not mutate the model response object in place.
        self.assertEqual(candidate["problem"]["problemKey"], "区间信号")

    def test_closed_loop_accepts_title_like_model_problem_key(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())
        first = draft_payload()
        first["problem"]["problemKey"] = "区间信号"
        second = draft_payload()
        second["problem"]["problemKey"] = "Interval Signal"
        client = FakeClient([
            first, second, plan_payload(), evidence_payload(), validator_payload(),
            primary_payload(), independent_payload(), tests_payload(), review_payload(),
        ])

        result = ProblemGenerationWorkflow(client, self.settings()).run(request)

        self.assertEqual(result["problem"]["problemKey"], "interval-signal")

    def test_draft_requires_two_to_five_samples_and_legacy_sync(self) -> None:
        value = draft_payload()
        value["problem"]["samples"] = [value["problem"]["samples"][0]]
        with self.assertRaisesRegex(ValidationError, "between 2 and 5"):
            validate_problem_draft(value)
        value = draft_payload()
        value["problem"]["sampleOutput"] = "mismatch\n"
        with self.assertRaisesRegex(ValidationError, "first sample"):
            validate_problem_draft(value)

    def test_draft_requires_exact_canonical_output_contract(self) -> None:
        value = draft_payload()
        value["problem"]["outputMode"] = "ANY"
        with self.assertRaisesRegex(ValidationError, r"outputMode must be EXACT"):
            validate_problem_draft(value)

        value = draft_payload()
        value["problem"]["outputDescription"] = (
            "If several pairs exist, any valid pair is accepted."
        )
        with self.assertRaisesRegex(ValidationError, r"canonical output"):
            validate_problem_draft(value)

    def test_draft_requires_non_blank_sample_outputs_like_java_protocol(self) -> None:
        for output_data in ("", "   ", "\n"):
            value = draft_payload()
            value["problem"]["samples"][1]["outputData"] = output_data
            with self.subTest(output_data=repr(output_data)):
                with self.assertRaisesRegex(ValidationError, r"samples\[1\]\.outputData must be a string"):
                    validate_problem_draft(value)
    def test_draft_rejects_sample_input_that_violates_input_spec(self) -> None:
        value = draft_payload()
        value["problem"]["samples"][1]["inputData"] = "2 3\n"

        with self.assertRaisesRegex(
            ValidationError,
            r"samples\[1\]\.inputData violates InputSpec: .*TOKEN_COUNT",
        ):
            validate_problem_draft(value)

    def test_sources_require_complete_language_role_matrix(self) -> None:
        value = primary_payload()
        with self.assertRaisesRegex(ValidationError, "exactly 4 entries"):
            validate_solution_sources(value, ("CPP17", "JAVA21"))

    def test_sources_reject_identical_primary_and_independent(self) -> None:
        value = sources_payload()
        value["solutions"][2]["sourceCode"] = value["solutions"][0]["sourceCode"]
        with self.assertRaisesRegex(ValidationError, "source must be different"):
            validate_solution_sources(value, ("CPP17", "JAVA21"))

    def test_correctness_evidence_requires_independent_executable_evidence(self) -> None:
        value = evidence_payload()
        value["evidence"][0]["independentFromSolutions"] = False
        with self.assertRaisesRegex(ValidationError, "independent"):
            validate_correctness_evidence(value)
        value = evidence_payload()
        value["evidence"][0]["executable"] = False
        with self.assertRaisesRegex(ValidationError, "executable"):
            validate_correctness_evidence(value)

    def test_tests_reject_java_canonical_duplicate_input_and_sample_collision(self) -> None:
        value = tests_payload()
        value["testCases"][1]["inputData"] = "3\r\n"
        with self.assertRaisesRegex(ValidationError, "duplicates"):
            validate_test_cases(value, 8)
        value = tests_payload()
        value["testCases"][0]["inputData"] = "1\r\n"
        with self.assertRaisesRegex(ValidationError, "sample duplicates"):
            validate_test_cases(value, 8, ("1\n", "2\n"))

    def test_new_workflow_canonicalization_matches_java_without_collapsing_structure(self) -> None:
        vectors = (
            ("1  2\r\n", "1  2\n"),
            ("1\n2 \r\n", "1\n2\n"),
            ("1\n\n", "1\n"),
            ("x\u00a0", "x\u00a0\n"),
        )
        for raw, expected in vectors:
            with self.subTest(raw=repr(raw)):
                self.assertEqual(canonical_input(raw), expected)
                self.assertEqual(canonical_input(raw), canonicalize_for_duplicate_check(raw))

        # Line boundaries and internal token spacing are meaningful to the
        # validator; only the Java duplicate-check-insignificant suffix may be
        # normalized.
        self.assertNotEqual(
            canonical_input("1 2\n3\n"),
            canonical_input("1\n2 3\n"),
        )

    def test_tests_reject_extra_or_missing_cases_instead_of_truncating(self) -> None:
        value = tests_payload()
        value["testCases"].append({"category": "NORMAL", "inputData": "99\n", "rationale": "extra"})
        with self.assertRaisesRegex(ValidationError, "exactly match"):
            validate_test_cases(value, 8)
    def test_tests_reject_input_that_violates_input_spec(self) -> None:
        value = tests_payload()
        value["testCases"][0]["inputData"] = "3 4\n"

        with self.assertRaisesRegex(ValidationError, r"testCases\[0\]\.inputData violates InputSpec: .*TOKEN_COUNT"):
            validate_test_cases(value, 8, input_spec=draft_payload()["inputSpec"])

    def test_single_reference_language_generates_only_two_programs(self) -> None:
        for language in ("CPP17", "JAVA21", "C17", "PYTHON3"):
            with self.subTest(language=language):
                payload = request_payload()
                payload["request"]["targetLanguages"] = [language]
                draft = draft_payload()
                draft["problem"]["supportedLanguages"] = [language]
                client = FakeClient([
                    draft, draft, plan_payload(), evidence_payload(), validator_payload(),
                    {"solutions": [source(language, "PRIMARY")]},
                    {"solutions": [source(language, "INDEPENDENT")]},
                    tests_payload(), review_payload(),
                ])
                result = ProblemGenerationWorkflow(client, self.settings()).run(
                    ProblemGenerationRequest.from_json(payload))
                self.assertCountEqual(
                    [(item["language"], item["role"]) for item in result["solutions"]],
                    [(language, "PRIMARY"), (language, "INDEPENDENT")])

    def test_closed_loop_returns_candidate_only_package(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())
        client = FakeClient([
            draft_payload(), draft_payload(), plan_payload(), evidence_payload(), validator_payload(),
            primary_payload(), independent_payload(), tests_payload(), review_payload(),
        ])
        result = ProblemGenerationWorkflow(client, self.settings()).run(request)
        self.assertEqual(result["problem"]["problemKey"], "interval-signal")
        self.assertEqual(len(result["problem"]["samples"]), 2)
        self.assertEqual(len(result["solutions"]), 4)
        self.assertEqual(len(result["testCases"]), 8)
        self.assertTrue(result["_meta"]["candidateOnly"])
        self.assertFalse(result["_meta"]["containsOfficialAnswers"])
        self.assertNotIn("expectedOutput", result)
        self.assertEqual(client.stages, [
            "problem_draft", "statement_samples", "solution_plan", "correctness_evidence",
            "validator", "primary_solutions", "independent_solutions", "test_plan", "review",
        ])
        self.assertTrue(client.invoke_options)
        self.assertTrue(all(
            options["request_timeout_seconds"] == 123
            for options in client.invoke_options
        ))

        independent_payloads = [
            payload for payload in client.payloads
            if payload["schemaName"] == "xcpc_independent_solutions"
        ]
        self.assertEqual(len(independent_payloads), 1)
        independent_data = independent_payloads[0]["data"]
        self.assertNotIn("primarySolutions", independent_data)
        serialized_independent_data = json.dumps(independent_data, ensure_ascii=False)
        for primary_solution in primary_payload()["solutions"]:
            self.assertNotIn(primary_solution["sourceCode"], serialized_independent_data)

    def test_deterministic_repair_request_is_strict(self) -> None:
        parsed = ProblemRepairRequest.from_json(repair_request_payload())

        self.assertEqual(parsed.request.difficulty, "MEDIUM")
        self.assertEqual(parsed.repair_targets, ("DRAFT", "SOLUTIONS"))
        self.assertIn("sample mismatch", parsed.issues[0])

        invalid = repair_request_payload([])
        invalid["feedback"]["repairTargets"] = []
        with self.assertRaisesRegex(ValidationError, "repairTargets"):
            ProblemRepairRequest.from_json(invalid)

    def test_repair_layout_only_used_for_model_output(self):
        value = ProblemRepairRequest.from_json(repair_request_payload(["DRAFT"]))
        fixed = draft_payload("Revised")
        fixed["inputSpec"] = draft_spec.for_model(fixed["inputSpec"])
        client = FakeClient([fixed, review_payload(True)])
        result = ProblemGenerationWorkflow(client, self.settings()).repair(value)
        self.assertEqual(client.payloads[0]["data"]["package"]["inputSpec"]["version"], 3)
        self.assertEqual(result["inputSpec"]["version"], 2)
        self.assertNotIn("arrayLengthFrom", result["inputSpec"]["lines"][0])

    def test_java_deterministic_feedback_triggers_targeted_repair_and_rereview(self) -> None:
        value = ProblemRepairRequest.from_json(repair_request_payload(["DRAFT"]))
        repaired = {
            "problem": draft_payload("Deterministically Repaired")["problem"],
            "inputSpec": draft_payload()["inputSpec"],
        }
        client = FakeClient([repaired, review_payload(True)])

        result = ProblemGenerationWorkflow(client, self.settings()).repair(value)

        self.assertEqual(result["problem"]["title"], "Deterministically Repaired")
        self.assertEqual(result["_meta"]["workflow"], "xcpc-problem-repair-v1")
        self.assertEqual(result["_meta"]["status"], "CANDIDATE_REPAIRED")
        self.assertEqual(client.stages, ["repair", "review"])
        repair_payload = client.payloads[0]["data"]
        self.assertTrue(repair_payload["deterministicFeedback"])
        self.assertEqual(repair_payload["repairTargets"], ["DRAFT"])
        self.assertNotIn("expectedOutput", json.dumps(repair_payload))

    def test_repair_retries_only_unreproducible_evidence_and_reviews_merged_patch(self):
        targets = ["DRAFT", "CORRECTNESS_EVIDENCE", "TEST_CASES"]
        evidence = evidence_payload()["evidence"]
        invalid = [dict(item, executable=False) for item in evidence]
        patch_data = {**draft_payload("Fixed"), **tests_payload(), "correctnessEvidence": invalid}
        client = FakeClient([
            draft_payload(), draft_payload(), plan_payload(), evidence_payload(), validator_payload(),
            primary_payload(), independent_payload(), tests_payload(), review_payload(False, targets),
            {k: v for k, v in patch_data.items() if k != "inputSpec"},
            patch_data, {"correctnessEvidence": evidence}, review_payload(True),
        ])
        settings = replace(self.settings(), llm_workflow_max_validation_retries=2)
        result = ProblemGenerationWorkflow(client, settings).run(ProblemGenerationRequest.from_json(request_payload()))
        repairs = [p for p in client.payloads if p["schemaName"] == "xcpc_repair"]
        self.assertEqual(len(repairs), 3)
        self.assertIn("inputSpec", repairs[1]["systemPrompt"])
        self.assertEqual(repairs[2]["data"]["repairTargets"], ["CORRECTNESS_EVIDENCE"])
        self.assertEqual(repairs[2]["data"]["review"]["repairTargets"], ["CORRECTNESS_EVIDENCE"])
        self.assertIn("executable=true", repairs[2]["systemPrompt"])
        self.assertEqual(result["correctnessEvidence"], evidence)
        self.assertEqual(result["problem"]["title"], "Fixed")
        self.assertEqual(client.stages[-1], "review")
        self.assertFalse(invalid[0]["executable"])

    def test_failed_evidence_retry_never_falls_back_to_old_evidence(self):
        targets = ["DRAFT", "CORRECTNESS_EVIDENCE"]
        invalid = [dict(item, executable=False) for item in evidence_payload()["evidence"]]
        patch_data = {**draft_payload("Changed"), "correctnessEvidence": invalid}
        for retry in ({"correctnessEvidence": invalid}, {**draft_payload(), "correctnessEvidence": evidence_payload()["evidence"]}):
            client = FakeClient([
                draft_payload(), draft_payload(), plan_payload(), evidence_payload(), validator_payload(),
                primary_payload(), independent_payload(), tests_payload(), review_payload(False, targets),
                patch_data, retry,
            ])
            from codingstar_agent.problem_workflow import ProblemFailure
            with self.assertRaises(ProblemFailure):
                ProblemGenerationWorkflow(client, self.settings()).run(ProblemGenerationRequest.from_json(request_payload()))
            self.assertEqual(client.stages[-2:], ["repair", "repair"])

    def test_review_repair_is_bounded(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())
        repaired = {
            "problem": draft_payload("Repaired")["problem"],
            "inputSpec": draft_payload()["inputSpec"],
        }
        client = FakeClient([
            draft_payload(), draft_payload(), plan_payload(), evidence_payload(), validator_payload(),
            primary_payload(), independent_payload(), tests_payload(), review_payload(False),
            repaired, review_payload(True),
        ])
        result = ProblemGenerationWorkflow(client, self.settings()).run(request)
        self.assertEqual(result["problem"]["title"], "Repaired")
        self.assertEqual(result["_meta"]["repairRounds"], 1)
        self.assertLessEqual(result["_meta"]["modelCalls"], result["_meta"]["maxCalls"])


    def test_review_requires_bounded_repair_targets(self) -> None:
        with self.assertRaisesRegex(ValidationError, "at least one repair target"):
            validate_review({
                "approved": False,
                "issues": ["semantic mismatch"],
                "repairGuidance": "fix it",
                "repairTargets": [],
            })
        with self.assertRaisesRegex(ValidationError, "must not request repairs"):
            validate_review({
                "approved": True,
                "issues": [],
                "repairGuidance": "",
                "repairTargets": ["DRAFT"],
            })

    def test_targeted_repair_preserves_unaffected_package_fields(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())
        corrected_plan = plan_payload()
        corrected_plan["algorithm"] = "Corrected algorithm only."
        client = FakeClient([
            draft_payload(), draft_payload(), plan_payload(), evidence_payload(), validator_payload(),
            primary_payload(), independent_payload(), tests_payload(),
            review_payload(False, ["SOLUTION_PLAN"]),
            {"solutionPlan": corrected_plan},
            review_payload(True),
        ])

        result = ProblemGenerationWorkflow(client, self.settings()).run(request)

        self.assertEqual(result["solutionPlan"]["algorithm"], "Corrected algorithm only.")
        self.assertEqual(result["problem"], draft_payload()["problem"])
        self.assertEqual(result["validator"], validator_payload())
        self.assertEqual(result["solutions"], sources_payload()["solutions"])
        repair_payload = next(
            payload for payload in client.payloads if payload["schemaName"] == "xcpc_repair"
        )
        self.assertIn("repairTargets", repair_payload["data"])
        self.assertEqual(repair_payload["data"]["repairTargets"], ["SOLUTION_PLAN"])

    def test_invalid_draft_sample_gets_one_bounded_validation_retry(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())
        invalid_draft = draft_payload()
        invalid_draft["problem"]["samples"][1]["inputData"] = "2 3\n"
        client = FakeClient([
            invalid_draft, draft_payload(), draft_payload(), plan_payload(), evidence_payload(),
            validator_payload(), primary_payload(), independent_payload(), tests_payload(),
            review_payload(),
        ])

        result = ProblemGenerationWorkflow(client, self.settings()).run(request)

        self.assertEqual(result["problem"]["samples"][1]["inputData"], "2\n")
        self.assertEqual(client.stages.count("problem_draft"), 2)
        retry_payloads = [
            payload for payload in client.payloads
            if payload["schemaName"] == "xcpc_problem_draft"
        ]
        self.assertEqual(len(retry_payloads), 2)
        self.assertIn("InputSpec", retry_payloads[1]["systemPrompt"])

    def test_invalid_test_plan_gets_one_bounded_validation_retry(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())
        invalid_tests = tests_payload()
        invalid_tests["testCases"][1]["inputData"] = invalid_tests["testCases"][0]["inputData"]
        client = FakeClient([
            draft_payload(), draft_payload(), plan_payload(), evidence_payload(), validator_payload(),
            primary_payload(), independent_payload(), invalid_tests, tests_payload(), review_payload(),
        ])

        result = ProblemGenerationWorkflow(client, self.settings()).run(request)

        self.assertEqual(len(result["testCases"]), 8)
        self.assertEqual(client.stages.count("test_plan"), 2)
        retry_payloads = [
            payload for payload in client.payloads
            if payload["schemaName"] == "xcpc_test_plan"
        ]
        self.assertEqual(len(retry_payloads), 2)
        self.assertIn("canonicalize", retry_payloads[1]["systemPrompt"])
        self.assertGreaterEqual(result["_meta"]["maxStageCalls"], result["_meta"]["stageCalls"])
        self.assertGreaterEqual(result["_meta"]["maxModelCalls"], result["_meta"]["modelCalls"])


if __name__ == "__main__":
    unittest.main()
