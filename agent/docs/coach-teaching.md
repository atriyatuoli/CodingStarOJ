# 学生教练教学案例

在 agent 目录运行，Python 3.11+。默认仅使用本地检索。首次建库建议核验本地 Open-R1 Codeforces M3 快照，缺少文件可省略 --source 使用内置清单，结果标注 snapshotVerified=false。

```powershell
python -m codingstar_agent.teaching build --source data/open-r1/m3/problems.jsonl
python -m codingstar_agent.teaching query "两层循环怎么不是平方复杂度" --summary 指针重置
python -m codingstar_agent.teaching query "两层循环怎么不是平方复杂度" --summary 指针不重置
python -m codingstar_agent.teaching query 546/C
python -m codingstar_agent.teaching query window --purpose plan
python -m codingstar_agent.teaching compare -k 1
```

## 来源与边界

build 输出 revision、11 个 Codeforces 题号和版本。来源为本地 M3 的 problems.jsonl，锁定 SHA256，仅核对编号。每个编号须属于 [中文方法卡](../problem_agent/knowledge/cards.py) 记录的来源。使用仓库作者审核的方法卡作内部规划，自写中文追问供学生使用，未经过教师试点。第三方题面、答案、提交均未授权外发或再分发。按 5b85f95 单轮评测盲测家族人工排除机器人转向、受限排列、等长切割、连通块计数和矩形面积及变体。使用显式白名单，评测变更须重新核对。对照只使用独立自写探针。

调用 codingstar_agent.teaching.retrieve(question, goal=..., summary=..., facts=..., correction=...)。summary 传文字摘要，不能据此断言代码行为。context 按字符预算保留事实、纠正，再选择完整追问，前两项超预算时仍保留。context 仅供内部使用。聊天复杂度分支只展示 student 的 text，题号为来源引用，不用于授予题库权限。plan 只供内部查看，含相近但会提前透露解法的观察，例如 window 的最左端点。eval 不可检索。

## 可选向量对照

只有管理员已核实硅基流动账号当天两个模型均免费且不会转付费时，才可配置 SILICONFLOW_API_KEY 和 COACH_SILICONFLOW_FREE_DATE（本地 YYYY-MM-DD）。无法确认时撤销配置。仅 CLI 主动选择向量方式才启用。外发限定自写教学标签和追问，查询只映射到固定标签。未读模型配置文件。使用 BAAI/bge-m3 和 BAAI/bge-reranker-v2-m3。遇限流、超时不重试，used 显示实际阶段。

```powershell
python -m codingstar_agent.teaching build --mode vector
python -m codingstar_agent.teaching query 贪心 --goal 优化 --mode rerank
python -m codingstar_agent.teaching compare -k 1
```

默认向量存本机 data/coach/index.json。复用本地 M3 Milvus 时，在建库和查询或对照命令均追加 --milvus，使用 MILVUS_URI 和 MILVUS_TOKEN，建库使用可建集合和授权的身份，查询切回 problem_agent_read。独立 coach_ 集合按材料和模型版本隔离。版本不符需重建。复现时保留代码提交、--index 文件及 compare 输出，线上服务更新可能改变排序。

compare 对照无检索、关键词、关键词候选内余弦排序、两种排名之和、再重排。每题一条目标，recall 是前 k 名命中的样本占比，orders 按目标记录命中顺序，changed 与上一组比较，elapsedMs 是该组总耗时。新版索引须重建。自写候选 prefix_answer 与前缀和边界问题语义相近，直接给出计算公式，参与排序后排除，blockedEarlyAnswers 记录拦截次数。disclosures 独立核对实际展示内容中的前缀和公式、最左端点等提前披露标记及用途，只覆盖已列规则。13 条自写探针本地关键词 Recall@1 为 13/13，未发现错误披露。受控 HTTP 测试覆盖顺序变化、超时、429 和外发范围。没有真实供应商、账单、Milvus 或教学效果实测。
