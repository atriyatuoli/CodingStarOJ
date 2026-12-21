import unittest
from test_llm_client import settings
from codingstar_agent.chat import Chat, parse_chat


class ChatTests(unittest.TestCase):
    def test_correction_and_follow_up_keep_new_approach_even_without_budget(self):
        chat = Chat(None, settings())
        correction = chat.run(parse_chat(dict(question="不是枚举，我想用双指针", history=[])))
        self.assertIn("双指针", correction["message"])
        follow = chat.run(parse_chat(dict(question="换个例子", history=[
            dict(question="不是枚举，我想用双指针", **correction)])))
        self.assertIn("双指针", follow["message"])
        self.assertIn("例", follow["message"])
        self.assertIn("贴", follow["message"])

    def test_example_uses_a_visible_sample_instead_of_an_unrelated_problem(self):
        result = Chat(None, settings()).run(parse_chat(dict(
            question="换个例子", statement="选区间\n样例输入\n4 9 12\n样例输出\n5", history=[])))
        self.assertIn("4 9 12", result["message"])
        self.assertNotIn("样例输出", result["message"])
