"""Teacher-facing explanations from committed facts only. Never render raw event payloads."""
import re
from datetime import datetime, timezone

from .knowledge.cards import METHODS


STEPS = {
    "CREATE": "已创建任务，等待启动",
    "DRAFT_STARTED": "开始出题，已登记本次任务的调用和 Token 上限",
    "MODEL_REQUEST": "正在请求模型选择下一步操作",
    "TOOL_REQUEST": "正在执行工具",
    "MODEL_RESULT": "已收到模型响应",
    "STD_PROPOSED": "已提交数学定义、标程和预测样例，等待编译",
    "COMPILED": "C++17 编译通过，接下来用公开样例运行标程",
    "SAMPLE_PASSED": "沙箱输出与预期一致，可以编写题面和题解",
    "DRAFT_SUBMITTED": "题面和题解字段齐全，等待教师核对语义与难度",
    "DRAFT_APPROVED": "教师已通过首轮审核，流程停止",
    "CHANGES_REQUESTED": "教师已退回，旧验证结果已失效。再次启动生成后按意见修改",
    "COMPILE_ERROR": "编译失败，需要修复标程后重新编译",
    "WRONG_ANSWER": "标程输出与预测样例不符，需要复核定义、代码和样例",
    "RUN_ERROR": "运行异常或超限，需要修复标程并重新验证",
    "TOOL_DENIED": "工具调用被拒绝，请检查当前阶段和参数格式",
    "MODEL_FAILURE": "模型调用失败，已暂停。请检查服务配置和配额",
    "JUDGE_FAILURE": "评测服务未能完成验证，已暂停。请检查 Judge 连接和执行协议",
    "PAUSED": "已暂停派发新操作",
    "RESUMED": "已解除暂停，可继续生成",
    "CANCELLED": "已取消任务",
    "UNCERTAIN": "远端结果未知，请按请求编号核对，系统不会自动重发",
    "BUDGET_EXHAUSTED": "任务预算耗尽，停止派发",
}
TOOLS_ZH = {"search_knowledge": "检索方法卡", "propose_std": "提交标程和样例",
            "compile": "编译标程", "run": "复算公开样例", "write_statement": "编写题面和题解"}
ERRORS = {
    "INVALID_CALL", "UNKNOWN_TOOL", "TOOL_FORBIDDEN", "INVALID_ARGUMENTS", "EXPECTED_SINGLE_INTEGER",
    "CONTEXT_OVERFLOW", "QUOTA_UNAVAILABLE", "INVALID_STATUS", "PROTOCOL_MISMATCH", "INVALID_RESPONSE",
    "CONNECTION_REFUSED", "INVALID_JUDGE_RESPONSE", "INVALID_ARTIFACT", "UNTRUSTED_METRICS",
}


def describe(state, action, data, at, previous_request):
    item = {"summary": STEPS.get(action, "任务已更新")}
    if at is not None:
        item["at"] = datetime.fromtimestamp(at / 1000, timezone.utc).isoformat(timespec="milliseconds")
        if previous_request and state.request_start_ms is not None and (
                not state.pending or action == "UNCERTAIN"):
            item["elapsed_ms"] = max(0, at - state.request_start_ms)
    if previous_request or state.pending:
        item["request_id"] = previous_request or state.pending
    if action in ("MODEL_RESULT", "TOOL_REQUEST"):
        name = state.call.get("name") if isinstance(state.call, dict) else None
        if isinstance(name, str) and name in TOOLS_ZH:
            item["tool"] = name
            item["summary"] = ("模型提议" if action == "MODEL_RESULT" else "正在") + TOOLS_ZH[name]
        if action == "MODEL_RESULT":
            item["tokens"] = data["tokens"]
    elif action == "KNOWLEDGE_SEARCHED":
        topics = [METHODS[k].topic for k in data["ids"] if k in METHODS]
        item["summary"] = "检索到 " + "、".join(topics) if topics else "未检索到方法卡，可继续设计"
        item["mode"] = state.search_mode
    elif action in ("TOOL_DENIED", "MODEL_FAILURE", "JUDGE_FAILURE"):
        code = data.get("feedback", "")
        if code in ERRORS or re.fullmatch(r"HTTP_[1-5][0-9]{2}", code):
            item["error_code"] = code
    elif action == "BUDGET_EXHAUSTED":
        item["exhausted"] = [name for name, value in (
            ("model_calls", state.models), ("tool_calls", state.tools), ("reported_tokens", state.tokens)
        ) if value >= state.limits["max_" + name]]
    return item


def timeline(history):
    current = history[-1]
    rows = []
    for snapshot in history:
        action = snapshot["last_action"]
        candidate = snapshot["candidate"]
        rows.append(dict(sequence=snapshot["sequence"], event=action, version=candidate["version"],
                         phase=candidate["phase"], status=snapshot["status"],
                         **snapshot.get("progress", {"summary": STEPS.get(action, "任务已更新")})))
    return {"state": current, "events": rows}
