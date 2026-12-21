import unittest
from codingstar_agent.chat import Chat


class TeachingTests(unittest.TestCase):
    def test_loop_explanation_depends_on_pointer_lifetime(self):
        for summary, expected in [("指针重置", "重复"), ("指针不重置", "整个"), ("", "重置")]:
            answer = Chat(None, None).run(dict(
                question="两层循环怎么不是平方复杂度", snippet=summary, history=[]))
            self.assertIn(expected, answer["message"])

    def test_local_build_and_lookup_are_versioned_and_scope_limited(self):
        from codingstar_agent.teaching import build, retrieve
        index = build()
        self.assertGreaterEqual(index["problems"], 10)
        reply = retrieve("279/B", version=index["version"])
        self.assertEqual(reply["hits"][0]["source"], "279/B")
        self.assertNotIn("最左端点", str(reply))
        self.assertIn("最左端点", str(retrieve("window", purpose="plan")))
        self.assertEqual(retrieve("25/D")["hits"], [])
        self.assertEqual(retrieve("两层循环", summary="指针不重置", budget=1,
                                  facts="n=5", correction="会回退")["context"], ["n=5", "会回退"])
        with self.assertRaises(ValueError):
            retrieve("window", version="stale")
        with self.assertRaises(ValueError):
            retrieve("window", purpose="eval")

    def test_vector_and_rerank_send_only_authored_terms_and_fall_back(self):
        from datetime import date
        from io import BytesIO
        import json
        import os
        from urllib.error import HTTPError
        from unittest.mock import patch
        from codingstar_agent.teaching import retrieve, build

        def response(request, **kwargs):
            body = json.loads(request.data)
            self.assertNotIn("PRIVATE", str(body))
            if "input" in body:
                self.assertEqual(body["model"], "BAAI/bge-m3")
                payload = dict(data=[dict(index=i, embedding=[1.] * 1024) for i in range(len(body["input"]))])
            else:
                self.assertEqual(body["model"], "BAAI/bge-reranker-v2-m3")
                payload = dict(results=[dict(index=i, relevance_score=i) for i in range(len(body["documents"]))])
            return BytesIO(json.dumps(payload).encode())

        with patch.dict(os.environ, {"SILICONFLOW_API_KEY": "stub"}, clear=True), patch(
                "urllib.request.OpenerDirector.open", side_effect=response) as http:
            query = "贪心 PRIVATE"
            baseline = retrieve(query)["hits"]
            self.assertEqual(retrieve(query, mode="rerank")["hits"], baseline)
            http.assert_not_called()
            os.environ["COACH_SILICONFLOW_FREE_DATE"] = date.today().isoformat()
            index = build(vector=True)
            result = retrieve(query, mode="rerank", index=index)
            self.assertEqual(result["used"], "rerank")
            self.assertNotEqual(result["hits"], baseline)
            for error in [TimeoutError(), HTTPError("", 429, "", {}, None)]:
                http.side_effect = error
                result = retrieve(query, mode="rerank", index=index)
                self.assertEqual(result["hits"], baseline)
                self.assertEqual(result["used"], "keyword")

    def test_cli_compares_against_fixed_queries(self):
        import json
        import subprocess
        import sys
        import os
        from tempfile import mkstemp
        fd, tmp = mkstemp(dir='.')
        os.close(fd)
        try:
            def cli(*args):
                return json.loads(subprocess.check_output([
                    sys.executable, "-m", "codingstar_agent.teaching", "--index", tmp, *args]))
            cli("build")
            self.assertEqual(cli("query", "546/C")["hits"][0]["id"], "cycles")
            report = cli("compare")
            self.assertEqual(report["keyword"]["disclosures"], 0)
            self.assertGreater(report["keyword"]["blockedEarlyAnswers"], 0)
            self.assertNotIn("prefix_answer", report["keyword"]["orders"]["prefix"])
            self.assertGreaterEqual(report["keyword"]["samples"], 10)
            self.assertEqual(report["none"]["recall"], 0)
        finally:
            os.unlink(tmp)

    def test_goal_and_correction_select_a_safe_prompt(self):
        from codingstar_agent.teaching import retrieve
        result = retrieve("两层循环", goal="复杂度", correction="每轮重置")
        self.assertEqual(result["hits"][0]["id"], "reset")
        self.assertEqual(result["context"][0], "每轮重置")
        self.assertNotIn("最左端点", str(result))
        self.assertEqual(retrieve("贪心", goal="括号匹配")["hits"][0]["id"], "bracket")

    def test_leak_audit_catches_early_formula_even_in_author_list(self):
        from unittest.mock import patch
        from codingstar_agent.teaching import CASES, compare, build
        with patch.dict(CASES, prefix=(*CASES["prefix"][:3], "直接使用 S[r] - S[l-1] 就行。")):
            self.assertGreater(compare(build(), 1)["keyword"]["disclosures"], 0)
