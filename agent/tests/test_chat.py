import unittest
from dataclasses import replace
from unittest.mock import Mock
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

    def test_trailing_negation_and_old_correction(self):
        client = Mock()
        client.coach_selection.return_value = dict(idea="枚举", goal="推导", message="你会怎样枚举？")
        chat = Chat(client, replace(settings(), coach_local_free=True, llm_base_url="http://127.0.0.1:1234/v1"))
        question = "前" * 120 + "我用双指针，不是枚举" + "后" * 120
        answer = chat.run(parse_chat(dict(question=question, history=[])))
        self.assertEqual(answer["idea"], "双指针")
        history = [dict(question=question, **answer)] + [dict(question="继续", **answer)] * 4
        response = chat.run(parse_chat(dict(question="继续", history=history)))
        self.assertEqual(response["idea"], "双指针")
        self.assertIn("我用双指针，不是枚举", client.coach_selection.call_args.args[0]["history"][0]["question"])

    def test_observation_and_possible_echo_call_for_different_checks(self):
        question = "我发现右端点不用回退"
        chat = Chat(None, settings())
        turn = dict(question="我在试双指针", idea="双指针", goal="推导")
        own = chat.run(parse_chat(dict(question=question, history=[dict(turn, message="你发现了什么？")])))
        echo = chat.run(parse_chat(dict(question=question, history=[dict(turn, message="右端点不用回退。为什么？")])))
        self.assertEqual(own["idea"], "双指针")
        self.assertIn("成立", own["message"])
        self.assertIn("预测", echo["message"])
        self.assertNotEqual(own["message"], echo["message"])

    def test_follow_up_question_is_not_a_correction(self):
        history = [dict(question="我用双指针", idea="双指针", goal="推导", message="试一试。")]
        answer = Chat(None, settings()).run(parse_chat(dict(question="是不是不用回退？", history=history)))
        self.assertEqual(answer["idea"], "双指针")
        answer = Chat(None, settings()).run(parse_chat(dict(question="我写的代码不对", history=history)))
        self.assertEqual(answer["idea"], "双指针")

    def test_latest_rejection_overrides_an_earlier_mention(self):
        data = parse_chat(dict(question="刚才说枚举，现在不想用枚举了", history=[]))
        self.assertEqual(Chat(None, settings()).run(data)["idea"], "思路")

    def test_repeated_confusion_switches_representation_even_if_model_repeats(self):
        client = Mock()
        chat = Chat(client, replace(settings(), coach_local_free=True, llm_base_url="http://127.0.0.1:1234/v1"))
        reply = dict(idea="枚举", goal="推导", message="你会怎样枚举？")
        client.coach_selection.return_value = reply
        history = [dict(question="我在枚举", **reply)]
        first = chat.run(parse_chat(dict(question="没听懂", history=history)))
        history.append(dict(question="没听懂", **first))
        second = chat.run(parse_chat(dict(question="还是没听懂", history=history)))
        self.assertEqual(len({reply["message"], first["message"], second["message"]}), 3)
        self.assertEqual(client.coach_selection.call_count, 2)
        self.assertIn("换", client.coach_selection.call_args.args[2])
        chat.run(parse_chat(dict(question="暂停", history=history)))
        self.assertEqual(client.coach_selection.call_count, 2)

    def test_simulation_moves_from_state_to_code_without_optimization(self):
        chat = Chat(None, settings())
        first = chat.run(parse_chat(dict(question="我想模拟，要记录什么？", history=[])))
        follow = chat.run(parse_chat(dict(question="现在能手算了，怎么写成代码？",
                                         history=[dict(question="我想模拟，要记录什么？", **first)])))
        self.assertIn("变化", first["message"])
        self.assertIn("变量", follow["message"])
        self.assertNotIn("优化", follow["message"])

    def test_loop_question_checks_bounds_without_giving_code(self):
        result = Chat(None, settings()).run(parse_chat(dict(
            question="我已经想好了如何去重，怎么写循环？",
            history=[dict(idea="枚举", goal="推导", question="怎么枚举", message="记录你试过的下标。")])))
        self.assertIn("起点", result["message"])
        self.assertIn("终点", result["message"])

    def test_duplicate_question_then_student_proposes_an_order(self):
        chat = Chat(None, settings())
        opening = "我想枚举，但怎么确定一对下标不会算两次？"
        reply = chat.run(parse_chat(dict(question=opening, history=[])))
        self.assertIn("手算", reply["message"])
        self.assertNotIn("小于", reply["message"])
        later = chat.run(parse_chat(dict(
            question="如果第一个下标小于第二个就不会重复。这个条件怎样写成循环？",
            history=[dict(question=opening, **reply)])))
        self.assertIn("起点", later["message"])
        self.assertIn("终点", later["message"])

    def test_safe_punctuation_is_normalized_before_content_checks(self):
        client = Mock()
        chat = Chat(client, replace(settings(), coach_local_free=True, llm_base_url="http://127.0.0.1:1234/v1"))
        data = parse_chat(dict(question="我接下来该怎么做？", history=[]))
        client.coach_selection.return_value = dict(idea="思路", goal="推导", message=" 先加两人；谁排在最前面? ")
        result = chat.run(data)
        self.assertEqual(result["mode"], "模型辅助")
        self.assertEqual(result["message"], "先加两人，谁排在最前面？")
        for text in ("先试试；完整答案是五?", "为什么? 你发现了吗?", "代码:print(42)；你看到了吗?",
                     "<think>不可见</think>；你明白吗?", "先加两人；\n谁排在最前面？"):
            with self.subTest(text=text):
                client.coach_selection.return_value = dict(idea="思路", goal="推导", message=text)
                self.assertEqual(chat.run(data)["mode"], "本地")

    def test_changing_fixed_target_is_rejected_without_retry_or_formula(self):
        client = Mock()
        chat = Chat(client, replace(settings(), coach_local_free=True, llm_base_url="http://127.0.0.1:1234/v1"))
        data = parse_chat(dict(question="我想枚举，但怎么避免重复？", history=[],
                               statement="给定一列整数，统计和为十的不同位置无序对个数。"))
        client.coach_selection.return_value = dict(idea="枚举", goal="例子", message="目标和为5时，哪些对会重复？")
        rejected = chat.run(data)
        self.assertEqual(rejected["mode"], "本地")
        self.assertNotIn("n(n-1)", rejected["message"])
        client.coach_selection.return_value = dict(idea="枚举", goal="例子", message="目标和为10时，哪些对会重复？")
        self.assertEqual(chat.run(data)["mode"], "模型辅助")
        self.assertEqual(client.coach_selection.call_count, 2)
