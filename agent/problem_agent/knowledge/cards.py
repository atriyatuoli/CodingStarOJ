"""Reviewed-at-authoring method notes, not predictions of missing editorial text."""
from dataclasses import dataclass


@dataclass(frozen=True)
class Method:
    source_ids: str
    topic: str
    applies: str
    observation: str
    proof: str

    def text(self):
        return f"{self.topic}。条件：{self.applies}。观察：{self.observation}。需证明：{self.proof}。"


METHODS = {
    "prefix": Method("363/B 433/B", "前缀和 prefix sum range query", "静态数组反复查询区间和",
                     "在数组左侧补零，闭区间和等于右端前缀减去左端前一个前缀", "边界与累计量的整数范围"),
    "contribution": Method("276/C", "差分 贡献法 range addition", "多个区间对元素重复计数",
                           "在两端标记增减，通过前缀和恢复覆盖次数，再交换求和次序", "每个区间的贡献恰好计算一次"),
    "equal_prefix": Method("1398/C 1520/D", "前缀和 哈希 equal prefix frequency", "区间和等于长度或差值等于下标差",
                           "移项消去长度项，再按相等的变换值统计先前位置", "只统计有序端点对，空前缀不得漏计"),
    "split": Method("466/C", "前缀和 三段等和 partition", "带负数的数组分割为三个非空等和连续段",
                    "扫描第二个切点并累计它之前合法的第一切点数量", "总和为零时仍须保证两个切点严格有序"),
    "window": Method("279/B 580/B", "滑动窗口 双指针 sliding window", "扩张右边界使成本不减且缩小窗口可恢复可行性",
                     "保持满足约束的最左端点，两个指针只向前推进", "移除的端点不会在之后重新成为最优"),
    "ends": Method("1669/F", "双指针 两端累加 two ends", "正权序列从左右两端选取不相交且等和的部分",
                   "优先增加和较小的一侧，在相等时记录候选", "两指针相遇时不能重复使用元素"),
    "rank": Method("474/B 706/B", "二分查找 lower bound upper bound", "有序序列上按阈值计数或按序号定位",
                   "明确寻找首个不小于还是首个严格大于目标的位置", "重复值、空区间和末尾插入位置"),
    "binary_answer": Method("670/D1 1201/C", "二分答案 binary search feasibility", "资源预算限制下最大化可达阈值",
                            "计算达到阈值所需的最小增量，二分最后一个可行值", "可行性单调，累加成本不溢出"),
    "value_dp": Method("455/A", "值域动态规划 independent set", "同值可累积收益且相邻数值互斥",
                       "按值合并权重，在跳过当前值和选取后跳过前一值间取优", "合并同值不会引入新冲突"),
    "knapsack": Method("189/A", "完全背包 unbounded knapsack", "恰好填满容量并最大化件数",
                       "按容量递增转移，区分不可达与收益为零", "转移覆盖最后一件物品的每种选择"),
    "count_dp": Method("474/D", "计数动态规划 前缀和 counting dp", "按长度统计方案并回答区间询问",
                       "按末段划分方案，对各长度计数求前缀和", "划分互斥且完整，模减法规范化"),
    "matching": Method("489/B", "排序 双指针 贪心匹配 sorted matching", "两组数按差值上限一一配对",
                       "比较最小的未配对值，无法匹配时丢弃较小值", "可匹配时交换两对不会降低匹配数量"),
    "reverse": Method("520/B", "逆向搜索 逆向贪心 reverse operations", "正整数允许翻倍和减一，求最少操作",
                      "从目标反推，奇数只能先加一，偶数考虑除二", "证明偶数先除二不劣并处理目标小于起点"),
    "tree": Method("580/C 115/A", "树 DFS 路径状态 tree traversal", "沿根到叶维护路径约束",
                   "每个分支传递独立状态，只有不可恢复的违规才能提前剪枝", "叶子判定与兄弟分支状态隔离"),
    "shortest": Method("20/C", "最短路 Dijkstra path reconstruction", "边权非负且需要还原路径",
                       "按暂定距离递增确定顶点，用前驱恢复路径", "非负权保证已确定距离不会再降低"),
    "dsu": Method("25/D 277/A", "并查集 连通分量 disjoint set union", "无向关系不断合并",
                  "用根代表连通集合，合并不同根时分量数减一", "合并关系与题意等价且孤立点被计入"),
    "bracket": Method("26/B", "括号匹配 greedy brackets", "最长合法括号子序列",
                      "遇到右括号时优先消耗一个尚未匹配的左括号", "贪心配对不会减少后续最优匹配数"),
    "cycles": Method("546/C", "模拟 环检测 cycle detection", "状态有限且下一步由当前状态唯一确定",
                     "记录双方完整有序状态，再次出现即进入循环", "状态编码包含决定后继的全部信息"),
    "sort_segment": Method("451/B", "排序 区间翻转 reverse segment", "判断一次连续段逆序能否排好序",
                           "定位与目标有序序列不同的首尾位置，翻转后验证全局", "已排序情形和区间外顺序"),
    "pairs": Method("459/B", "最值 组合计数 extreme pairs", "统计差值绝对值最大的无序数对",
                    "最大值与最小值频数相乘，全相等时改用组合数", "排除重复和自配对"),
    "minimum_range": Method("337/A", "排序 滑动窗口 minimum spread", "选固定个数使极差最小",
                            "排序后只检查长度固定的连续窗口", "非连续选择可替换成跨度不大的连续段"),
    "geometry": Method("1/A", "向上取整 覆盖矩形 ceiling division", "用坐标轴对齐的同尺寸正方形覆盖矩形",
                       "分别向上取整两个维度后相乘", "构造覆盖并给出不能少用的下界"),
    "histogram": Method("268/A", "频率统计 frequency counting", "两类属性相等时计算有序配对",
                        "按一类属性计频，遍历另一类并累加匹配数量", "检查是否允许同一对象与自身配对"),
    "divisors": Method("1899/B", "枚举约数 分块 prefix block sums", "划分等长块且必须整除总长度",
                       "只枚举总长度的约数，借助前缀和比较各块的和", "所有合法块长都被枚举且覆盖完整数组"),
}
