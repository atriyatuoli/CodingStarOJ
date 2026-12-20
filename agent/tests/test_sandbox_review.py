import json
import time
import unittest
from dataclasses import replace

from codingstar_agent.invocation import Invocation, current_invocation
from codingstar_agent.problem_schemas import ProblemGenerationRequest, ProblemRepairRequest, validate_review, ValidationError
from codingstar_agent.problem_workflow import ProblemGenerationWorkflow, ProblemFailure
import test_problem_generation as fixture


class SandboxReviewTests(unittest.TestCase):
    def setUp(self):
        self.settings = replace(fixture.ProblemGenerationTests().settings(), llm_workflow_max_validation_retries=2)
        self.inv = Invocation({"X-AI-Task": "apg_review", "X-AI-Request": "test", "X-AI-Attempt": "1"}, time.monotonic()+60)
        self.inv.sandbox_review = True
        token = current_invocation.set(self.inv)
        self.addCleanup(current_invocation.reset, token)

    def workflow(self, answers):
        self.client = fixture.FakeClient(answers)
        return ProblemGenerationWorkflow(self.client, self.settings)

    def payload(self):
        package = fixture.package_payload()
        return dict(request=fixture.request_payload()["request"], package=package,
                    checks=dict(samples=len(package['problem']['samples']), cases=len(package['testCases']),
                                solutions=len(package['solutions']), validatorPassed=True, differentialPassed=True))

    def test_no_early_review_on_generate_or_repair(self):
        flow = self.workflow([fixture.draft_payload(), fixture.chinese_draft_payload(),
                              fixture.chinese_draft_payload(), fixture.plan_payload(),
                              fixture.evidence_payload(), fixture.validator_payload(), fixture.primary_payload(),
                              fixture.independent_payload(), fixture.tests_payload()])
        result = flow.run(ProblemGenerationRequest.from_json(fixture.request_payload()))
        self.assertNotIn("review", self.client.stages)
        self.assertEqual(result["review"], {"pendingSandbox": True})
        self.assertIn("上次题面缺少中文", self.client.payloads[1]["systemPrompt"])
        flow = self.workflow([fixture.chinese_draft_payload()])
        patch = flow.repair(ProblemRepairRequest.from_json(fixture.repair_request_payload(["DRAFT"])))
        self.assertEqual(self.client.stages, ["repair"])
        self.assertEqual(patch["review"], {"pendingSandbox": True})

    def test_replay_failed_reviews_and_bounded_correction(self):
        for length in (1085, 1392, 1701):
            bad = dict(fixture.review_payload(False), issues=["x"*length])
            flow = self.workflow([bad, fixture.review_payload()])
            self.assertTrue(flow.review_checked(self.payload())["review"]["approved"])
            self.assertIn("1000", self.client.payloads[1]["systemPrompt"])
            self.assertNotIn("x"*100, self.client.payloads[1]["systemPrompt"])
        invalid = dict(fixture.review_payload(False), repairTargets=[])
        flow = self.workflow([invalid, invalid])
        with self.assertRaises(ProblemFailure) as caught:
            flow.review_checked(self.payload())
        self.assertEqual(caught.exception.rule, "REVIEW_TARGETS_MISSING")
        self.assertEqual(self.client.stages, ["review","review"])

    def test_check_facts_and_verdict_are_not_inferred(self):
        flow = self.workflow([fixture.review_payload(False, ["TEST_CASES"])])
        for change in ({"cases":0}, {"validatorPassed":False}, {"differentialPassed":1}, {"sourceCode":"private"}):
            body = self.payload()
            body["checks"].update(change)
            with self.assertRaises(ValidationError):
                flow.review_checked(body)
        self.assertFalse(flow.review_checked(self.payload())["review"]["approved"])
        self.assertEqual(self.client.stages, ["review"])
        self.assertTrue(self.client.payloads[0]["data"]["checks"]["validatorPassed"])

    def test_generator_sizes_are_supplied_by_the_caller_and_evidence_predates_checks(self):
        body = self.payload()
        plan = {"language": "CPP17", "sourceCode": "int main(){}",
                "cases": [{"size": i + 1, "category": item["category"], "rationale": "edge"}
                          for i, item in enumerate(body["package"]["testCases"])]}
        body["package"]["testCases"] = plan
        for changed in (True, False):
            body["checks"]["rescaled"] = changed
            flow = self.workflow([fixture.review_payload(False, ["TEST_CASES"])])
            self.assertFalse(flow.review_checked(body)["review"]["approved"])
            prompt = self.client.payloads[0]["systemPrompt"]
            self.assertIn("cases[i-1].size", prompt)
            self.assertIn("1=1, 2=2, 3=3", prompt)
            self.assertIn("BEFORE the sandbox", prompt)
            self.assertIn("Executed scope: 8 generated cases, 2 public samples", prompt)
            self.assertIn("Do not require the plan to restate", prompt)
            self.assertIn("alternating", prompt)
            self.assertIn("reachable", prompt)
            self.assertEqual("Executed descriptor indices: 1..8" in prompt, not changed)
            self.assertEqual("No size was adjusted" in prompt, not changed)
        body["checks"]["rescaled"] = 0
        with self.assertRaises(ValidationError):
            self.workflow([]).review_checked(body)

    def test_contract_boundaries(self):
        schema = ProblemGenerationWorkflow._review_schema()["properties"]
        self.assertEqual(schema["issues"]["items"]["maxLength"],1000)
        validate_review(dict(fixture.review_payload(False), issues=["a"*1000]))
        for bad in (dict(fixture.review_payload(False), issues=["a"*1001]),
                    dict(fixture.review_payload(), issues=["contradiction"]),
                    dict(fixture.review_payload(False), issues=[])):
            with self.assertRaises(ValidationError):
                validate_review(bad)
