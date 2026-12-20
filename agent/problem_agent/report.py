"""Offline timeline. No scripts, remote assets or model-generated markup."""
from html import escape
import json


STATUS = {"WAITING_HUMAN_REVIEW": "等待教师审核", "APPROVED": "首轮审核通过",
          "RUNNING": "进行中", "PAUSED": "已暂停", "CANCELLED": "已取消",
          "BUDGET_EXHAUSTED": "预算耗尽", "UNCERTAIN": "远端结果未知"}
CHECKS = {"compile": "编译", "sample": "样例", "statement_fields": "题面字段",
          "semantic_equivalence": "语义一致性", "difficulty": "难度"}
RESULT = {"PASS": "通过", "FAIL": "失败", "NOT_CHECKED": "未验证"}
STYLE = """
body{margin:0;background:#f4f6f9;color:#172b40;font:16px/1.7 system-ui,sans-serif}
main{max-width:880px;margin:auto;padding:5vw 4vw;overflow-wrap:anywhere}
small,footer{color:#536679}h1,h2{margin:.35em 0}h2{font-size:19px;margin-top:1.6em}
section,details{background:white;border:1px solid #dfe5ed;border-radius:12px;padding:16px 22px}
section{display:flex;flex-wrap:wrap;gap:12px 28px}
strong{color:#006858}details{margin:9px 0}summary{cursor:pointer}
summary::marker{color:#097a68}b{font:14px monospace;color:#536679;margin:0 14px 0 6px}
pre{white-space:pre-wrap;overflow-wrap:anywhere;font-size:13px;background:#f1f5f9;padding:14px}
.FAIL,.error{color:#b33424}.PASS{color:#006858}footer{margin-top:24px;font-size:14px}
"""


def render(report):
    state, rows = report["state"], report["events"]
    status = STATUS.get(state["status"], state["status"])
    budget = state.get("budget", {})
    parts = ['<!doctype html><html lang="zh-CN"><meta charset="utf-8">',
             '<meta name="viewport" content="width=device-width,initial-scale=1">',
             '<title>出题记录</title><style>' + STYLE + '</style><main>',
             f'<small>CodingStarOJ　/　出题记录　/　{escape(state["task_id"])}</small>',
             f'<h1>{escape(status)}　<small>V{state["candidate"]["version"]}</small></h1>',
             f'<p>{escape(rows[-1]["summary"])}</p>']
    if budget:
        parts.append("<section>")
        for name, label in (("model_calls","模型调用"), ("tool_calls","工具调用"), ("reported_tokens","生成 Token")):
            parts.append(f'<span>{label}　<strong>{budget[name]:,}</strong> / {budget["max_"+name]:,}</span>')
        parts.append("</section>")
    if state.get("evaluation"):
        parts.append("<h2>当前版本检查</h2><section>")
        for key, label in CHECKS.items():
            value = state["evaluation"][key]
            parts.append(f'<span>{label}　<span class="{escape(value)}">{RESULT[value]}</span></span>')
        parts.append("</section>")
    parts.append('<h2>执行进度</h2><small>点击步骤可查看关联请求和技术记录</small>')
    for row in rows:
        if row["event"] in ("MODEL_REQUEST","MODEL_RESULT","TOOL_REQUEST") and row is not rows[-1]:
            continue
        error = "error" if row["event"] in {"WRONG_ANSWER","RUN_ERROR","COMPILE_ERROR","TOOL_DENIED",
                "MODEL_FAILURE","JUDGE_FAILURE","UNCERTAIN","BUDGET_EXHAUSTED"} else ""
        elapsed = f'　<small>{row["elapsed_ms"]:,} ms</small>' if "elapsed_ms" in row else ""
        details = [r for r in rows if r is row or (row.get("request_id") and r.get("request_id")==row["request_id"])]
        parts.append(f'<details><summary class="{error}"><b>#{row["sequence"]} · V{row["version"]}</b>'
                     f'{escape(row["summary"])}{elapsed}</summary>{dump(details)}</details>')
    parts.append(f'<details><summary>全部 {len(rows)} 条事件与模型用量</summary>{dump(rows)}</details>')
    parts.append('<footer>本页是导出时的快照。时间使用 UTC，耗时仅覆盖对应请求。缺少历史计时的步骤不显示耗时。'
                 '生成 Token 不含检索。公开样例通过只表明该样例与预测结果一致。</footer></main></html>')
    return "".join(parts)


def dump(rows):
    return "<pre>" + escape(json.dumps(rows, ensure_ascii=False, indent=2)) + "</pre>"
