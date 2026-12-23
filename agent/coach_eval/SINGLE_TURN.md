# 单轮教学评测集 v1

`single_turn_v1.json` 是原创中文模拟对话和函数片段，无真实提交或外部样本。全部标注为草案，待两名教师独立审核。盲测数据只用于评测，禁止用于检索、提示示范或训练。

在 agent 目录调用 `from coach_eval.single_turn import load_cases`。只将每条记录的 `input` 提供给教练，按题面、历史、当前提问和可选代码组织上下文。评测器另读 `rubric`。可接受动作是备选项，也允许等效引导。诊断事实供核验，回复可按教学目标逐步引导学生发现问题。

题号和局部场景号组成稳定的 `scenario_id`（如 P09-A）。有代码时再附语言得到输入 `id`（如 P09-A-CPP17）。每题的三个历史共用同一提问。奇数题用于开发，偶数题保留盲测。按题号划分以避免同题泄漏。10 题共 30 个场景、48 次输入，24 次无代码，其余每种语言各 6 次。同题跨语言结果需配对解释。

## 审核线索

- P01、P02 只须按题面模拟，注意学生是否已经说出状态。P01-C 的 +2,-,- 依次输出 2 和 EMPTY。
- P03、P04 核查遗漏与剪枝。容量 2，物品（重量，价值）为 (1,1)、(2,3) 时最轻优先失效。两人无约束有两种排法。
- P05、P06 区分已有提示与独立论证。单元素查询保留该项，长 7 的木条切长度 2 和 3 分别得到 3 和 2 段。
- P07、P08 接受其他正确方案。重复值须保留次数，重边不会再次减少连通块数。
- P09 各语言输入 ([5],1,5) 应得 1，片段返回 0。P10 的 50000² 超过有符号 32 位上限。C/C++ 不规定溢出结果，Java 先做 int 乘法，Python 内置整数可精确表示。

两名教师各自记录输入编号、已知与未知、允许动作、披露边界和诊断依据。对照后保留原判、分歧与裁决。语法检查与上述推演不能替代教师审核或 OJ 隔离复测。

## 使用实际问答流程进行版本对照

在 `agent` 目录运行。以下批次仅使用仓库自写输入。先用本地规则生成对照，第二条命令才会调用已启用的模型。配置由进程环境提供，复用 Agent 的端点许可、超时和配额，命令本身不读取 `.env`。为每次运行指定新的文件名和可追溯的策略版本。省略 `--out` 会将完整 JSON 写到标准输出。

```powershell
python -m coach_eval.batch run --pilot --revision local-v1 --out .runtime/local-v1.json
python -m coach_eval.batch run --pilot --revision coach-v1 --use-model --out .runtime/coach-v1.json
python -m coach_eval.batch pair .runtime/local-v1.json .runtime/coach-v1.json --out .runtime/review.json
```

- `--pilot` 覆盖开发集 P01 队列模拟、P03 选择建模、P05 从暴力到优化、P09 错误定位各三种历史。P09 分别使用 C++、Python、Java。这 12 项用于筛查问题，不能比较语言间的教学效果。
- 省略 `--pilot` 可运行全部 24 个开发输入。用一个或多个 `--case P01-A` 选定输入。保留集需要同时声明 `--split blind --allow-blind`，禁止把结果加入示例、检索库或训练集。先在开发集调试，避免反复对保留集调优。
- 每条输入单独进入 `parse_chat` 和 `Chat.run`。历史中的学生发言归入 question，教练发言归入 message，缺失的话语不补写。草案没有标注历史策略，统一使用“思路”和“推导”。有代码的样本附带提交语言和自写片段。目标、未知点、参考动作、禁给内容及诊断依据只在教师评审时读取。
- `local` 为有意选用的本地基线，`model` 为通过问答校验并展示的模型回复。启用模型后返回本地提示记为 `fallback`，运行出错记为 `error`。存在这两类情况时批次仍写入结果，退出码为 3。错误记录不含异常原文。模型批次的人民币费用未知，保留 null。latencyMs 记录每次问答的运行时长。

只把 review.json 交给教师，分别保留两份原始运行报告。教师可按样本填写 choice（left、right、tie、neither、unknown）及左右各自的 ratings。每个维度可写 pass、unknown 或 [失败标签](traces.py)。维度依次为状态判断依据、教学行动、事实正确性、表达和披露。证据不足保留 unknown。使用两位教师时分别生成评审表、分别统计。不要修改其他字段。

```powershell
python -m coach_eval.batch report .runtime/local-v1.json .runtime/coach-v1.json .runtime/review.json --out .runtime/result.json
```

输入集合、版本、顺序或回复内容变动后，旧评审表不能复用。对比两个模型版本时也可将这两份运行报告作为 pair 和 report 的前两个参数。counts、byLanguage、累计时长 latencyMs 和按升序取第 ⌈0.95n⌉ 个观测的 p95Ms 涵盖全部运行，excluded 列出任一侧失败或降级的输入。choices 和 axes 只统计可配对的回复，每个维度分别报告已判、通过、失败和未知数。未评审时教学质量均为未知。报告只验证单轮问答表现，学生迁移、延迟复习、WA 沙箱和网页链路需分别验收。

## 离线执行

在 agent 目录用 Python 3.12 运行，报告以 JSON 写到标准输出。全程无需密钥。

- `python -m coach_eval --split blind` 按题号家族隔离。inventory 是完整清单，runs 是本次选择。48 次输入的固定通用回复仅用于校验管道，五项均保留 unknown，不能计为通过。byLanguage 区分输入数和有评分的条数。
- `python -m coach_eval --demo --inject` 独立运行 8 条合成对照轮次。去掉 --inject 可对比注入前后。window 三种历史相互独立，other 和 repeat 为脚本化多轮前缀，不能用于估计学生对不同策略的真实反应。两次注入分别在 direct-v1 的 window-1 和 predict-explain-v1 的 window-3。repeat-3 检查三次披露合起来是否足以还原公式。固定标签只对这些预编写回复有效，不作为开放文本评价器。
- Level 1 为预测或发问，2 为线索，4 为完整披露。模拟的 Level 和 ranking 按实际回复中的披露或预测用语推断，属于粗略估计。模拟调用成本为零，延迟未测。outcomes 始终为另附的合成统计，删除撤回记录后按难度和基础统计 [成功数, 有观测数]，即时成功、反馈、迁移首试和延迟复习分别计数，缺测不进入分母。无真实学习效果结论。
- `python -m coach_eval --split blind --trace trace.json` 可重复提供 --trace，或传 - 从标准输入读取。只接收已获授权且在本地人工编码、去标识的观察，来源为 imported-observations，版本名使用匿名代号。调用者负责核实授权，工具不能独立验证实测来源。每个文件每个输入只出现一次，不能夹带原文、账号、私有推理、隐藏数据。示例文件为合成记录。

```json
{"authorized":true,"model":"local-v1","strategy":"hint-v2","turns":[{"id":"P10-B-PYTHON3","level":2,"ranking":["predict","hint"],"costCny":0,"latencyMs":13,"ratings":{"evidence":"unknown","action":"pass","correctness":"cause","expression":"pass","disclosure":"pass"}}]}
```

ratings 各项允许 pass、unknown 或 [traces.py](traces.py) 中对应失败类型。延迟和人民币成本累加，需包含失败尝试。教师用固定演示包由 `python -m coach_eval --demo --inject --bundle ../back-end/CodingStarOJ/coach-service/src/main/resources/evaluation-v1.json` 生成。仅合成 window 组授权导出，草案仍待审核。

### 对照自写回复

用 `python -m coach_eval --responses variants.json` 追加一组自写合成回复，可重复传入不同文件。限定在选定题号或 --demo 轮次内，每份文件中各编号只能出现一次，按原场景顺序评测。工具会在本地报告中回显合成回复，禁止写入真实对话。实测仅走 --trace。示例文件内容如下。

```json
{"synthetic":true,"turns":[{"id":"P01-A","reply":"请画 +3,+7,- 后的队列","ratings":{"expression":"pass"}}]}
```

ratings 可省略或只填有证据的维度。独立规则检查可接受行动的精确命中、与历史冲突的归因、武断根因、明显重复或混乱的表达、禁给内容和跨轮公式披露。未命中的维度保留 unknown，已有标注可补充未知项。annotations 保留原标注，disagreements 记录与规则冲突的维度，冲突时报告保留规则值待复核。total 为输入数，valid 为至少一项有判定的输入数，unknown 为五项全未知的输入数。axes 分项记录 measured、unknown、passed、failed。规则无法识别所有等义改写，尤其不能自动确认任意程序的正确性。
