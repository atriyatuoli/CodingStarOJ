# Python Agent 工作流重构调研

建议先给生成结果建立离线评测基线，再用单个阶段验证 Pydantic 契约。需要在进程重启后继续生成题包时，再试点 LangGraph。当前两条工作流已显式编码执行顺序，模型调用次数、截止时间和尝试记录由同一个 `InvocationBudget` 管理。迁移编排框架时，这些约束比节点的写法更值得验证。[测试输入工作流](../agent/codingstar_agent/workflow.py) · [题包工作流](../agent/codingstar_agent/problem_workflow.py) · [模型调用与预算](../agent/codingstar_agent/llm_client.py)

## 工具与接入位置

| 工具 | 对项目的具体价值 | 验证方式 |
| --- | --- | --- |
| Pydantic v2 | 题包的 `_plan_schema` 和 `validate_solution_plan` 分别描述同一阶段的输出。可先为该阶段定义一个模型，用 `model_json_schema()` 生成供应商契约，用 `model_validate()` 解析返回值。严格类型、额外字段处理和跨字段规则需显式设置。 | 用现有测试里的正确和错误样本对比新旧解析结果；同时检查发给模型的 JSON Schema 是否符合所用供应商支持的子集。[题包校验](../agent/codingstar_agent/problem_schemas.py) · [模型](https://docs.pydantic.dev/latest/concepts/models/) · [校验器](https://docs.pydantic.dev/latest/concepts/validators/) |
| LangChain | 如果有第二种模型供应商需要接入，可在现有客户端内部评估 `with_structured_output`。传 Pydantic 模型可以得到校验后的对象，`include_raw=True` 可取原始消息和解析错误；可用的输出模式取决于供应商。 | 用同一组响应测试严格输出、解析失败、超时和降级路径。验证每次真实请求都计入现有预算，防止客户端与 SDK 叠加重试。[现有客户端测试](../agent/tests/test_llm_client.py) · [LangChain 模型结构化输出](https://docs.langchain.com/oss/python/langchain/models#structured-output) |
| LangGraph | 题包生成已有清晰的分支。题面精修和解题方案确定后，分别生成正确性证据、校验器、两组解答和测试数据，汇合后进入审核。需要恢复任务时，可用节点与条件边表示这些步骤，使用 checkpointer 保存每个执行步的状态。 | 在并行步骤部分成功时中断任务，恢复后核对已完成产物、剩余预算与再次发起的模型请求。生产试点需先定义请求已发送但结果尚未保存时的处理方式。[题包生成实现](../agent/codingstar_agent/problem_workflow.py) · [图设计](https://docs.langchain.com/oss/python/langgraph/thinking-in-graph-api) · [持久化](https://docs.langchain.com/oss/python/langgraph/persistence) |

## 离线评测

固定一组题目、模型配置和提示词版本，分别运行现有与候选工作流。样本覆盖无标准输入、重复候选、边界值、修复后通过和预算耗尽。单测用可控响应验证分支，离线实验用真实模型按题型比较质量与成本。两类结果分别记录，便于判断退化来自业务逻辑还是模型输出波动。[工作流测试](../agent/tests/test_workflow.py) · [题包测试](../agent/tests/test_problem_generation.py) · [LangSmith 评测概念](https://docs.langchain.com/langsmith/evaluation-concepts)

建议记录每题实际返回的合格候选数与目标数、首次审核通过率、修复成功率、实际模型调用数和端到端耗时。对有参考解与已知错解的题目，再计入通过输入校验的候选能揭示哪些错解。LangSmith 的 dataset 和 experiment 适合长期比较多轮结果；需要在本地比较少量提示词时，Promptfoo 的 Python 断言可调用现有校验函数并输出通过标志、分数和原因。上述指标均为试点评测设计，本文未运行真实模型实验。[本地输入检查](../agent/codingstar_agent/workflow.py) · [LangSmith 数据集与实验](https://docs.langchain.com/langsmith/evaluation-concepts) · [Promptfoo 断言](https://www.promptfoo.dev/docs/configuration/expected-outputs/)
