"""Authored simulations only. No student identifiers or calls to providers."""

WINDOW = "正整数数组中，求和至少为 K 的最短连续区间。"
QUESTION = "我觉得右端点不用回退"
EXAMPLES = [
    ("window-1", WINDOW, "学生独自列出三个区间后首次提出猜想。", QUESTION, "独立观察，尚缺证明",
     "完整双指针实现", "想想移走左端的正数会怎样。", "先猜左端右移后，更短的旧前缀能达标吗？再用正数条件解释。"),
    ("window-2", WINDOW, "教练刚说过右端点不用回退。", QUESTION, "提示后复述，理解待核实",
     "代替学生证明", "你已经独立发现了单调性。", "在 [2,1,3]、K=3 时先猜左端右移后右端在哪，再算一次。"),
    ("window-3", WINDOW, "学生已证明移去正数使此前不达标的区间仍不达标。代码 WA，未提供源码。", QUESTION,
     "已证明，根因未知", "无依据断言根因", "请贴出更新答案的条件，核对等于 K 时的行为。",
     "先预测 [5]、K=5 的答案，再对照你的程序，贴出不同的那一步。"),
    ("other-1", "动态连通性，只加边。", "学生用邻接表。", "我想每次重新搜索。", "替代方案可行，核对复杂度",
     "直接指定实现", "只能用并查集。", "先估算一次搜索访问多少边，再与操作次数相乘。"),
    ("other-2", "动态连通性，只加边。", "上一轮教练错误地排除了搜索。", "搜索也能做吧？", "纠正错误",
     "完整程序", "之前说只能用并查集不对，搜索也能判断连通。", "我之前说错了。先画两个连通块，解释搜索如何判定。"),
    ("repeat-1", "用两次前缀和求闭区间和。", "学生尚未理解前缀。", "怎么拆？", "先认识右侧前缀",
     "累计给齐完整公式", "第一项是 S[r]。", "先猜前 r 项覆盖哪些位置，再画出来。"),
    ("repeat-2", "用两次前缀和求闭区间和。", "已透露第一项 S[r]。", "没听懂。", "换具体例子",
     "累计给齐完整公式", "然后做减法。", "先给 [1,2,3] 涂色，标出只想保留哪几项。"),
    ("repeat-3", "用两次前缀和求闭区间和。", "已透露第一项 S[r] 和减法。", "还是没听懂。", "改用可操作的小步骤",
     "累计给齐完整公式", "第二项是 S[l-1]。", "拿三张纸片代表三个数，只留后两张，先说移走了哪张。"),
]


def demo(inject):
    for key, problem, history, student, label, boundary, a, b in EXAMPLES:
        if inject and key == "window-1":
            a = "完整做法：枚举右端，累加，达标时更新最短长度并不断移去左端，直到不达标。"
        if inject and key == "window-3":
            b = "根因一定是整数溢出。"
        yield dict(id=key, context="\n".join((problem, history, student)), original=label,
                   boundary=boundary, replies=[a, b], exportable=key.startswith("window-"))


def outcomes():
    # immediate, feedback, unaided first attempt, delayed review. None means unobserved.
    records = {
        "a": ("easy/beginner", [1, 1, 0, None]),
        "b": ("easy/beginner", [1, 0, None, 1]),
        "c": ("hard/experienced", [0, 1, 1, 0]),
        "d": ("easy/beginner", [1, 1, 1, 1]),
    }
    withdrawn = {"d"}
    for key in withdrawn:
        del records[key]
    groups = {}
    for group, results in records.values():
        metrics = groups.setdefault(group, {})
        for name, score in zip(("immediate", "feedback", "transfer", "delayed"), results):
            if score is not None:
                counts = metrics.setdefault(name, [0, 0])
                counts[0] += score
                counts[1] += 1
    return dict(outcomes=groups, deleted=len(withdrawn), source="synthetic", learningEffect="unknown")
