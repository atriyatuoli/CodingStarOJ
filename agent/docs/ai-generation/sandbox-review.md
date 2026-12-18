# 沙箱后审核验收

对应[故障复盘](review-2026-12-13.md)和[架构决定](adr-sandbox-review.md)。

| 任务 | 验收条件 | 回归入口 |
|---|---|---|
| 12 | 1,000 字符边界一致。超长、目标缺失及矛盾结论分别分类。最多补正一次，不回传异常原文 | test_sandbox_review.py、AiProblemGenerationAgentClientTests |
| 13 | 生成和修复不提前审核。多程序核对后才发出审核请求。修改后重新执行，成功停在教师审核 | AiProblemGenerationServiceImplTests、DurableAiTaskHttpTests |
| 14 | 拒审显示要求修改，回答无效显示未取得结论，传输不明保留人工核对入口。审批矛盾时不发布 | test_problem_generation_http.py、problemGenerationProgress.test.mjs、replay-generation-error.cjs |
| 15 | 归档被拒草稿，失效目标阶段，未受影响的阶段继续做摘要检查。无效审核回答不能耗用内容修复次数 | DurableAiTaskHttpTests、AiProblemGenerationServiceImplTests |
| 18 | 使用脱敏构造数据复现超长与无目标拒审。保留已有的样例冲突、重复输入、沙箱补测、证据重试与断点恢复测试 | test_sandbox_review.py、test_problem_generation.py、ProblemGeneratorCollisionTests、problem_replay.py |

## 运行方式

在 agent 目录执行 `.venv/Scripts/python.exe -m unittest discover -s tests`。在 back-end/CodingStarOJ 目录执行以下命令。

```powershell
mvn -o -pl problem-service -am package '-Dtest=AiProblemGenerationAgentClientTests,ProblemStageStreamTests,DurableAiTaskHttpTests,AiProblemGenerationServiceImplTests,ProblemGeneratorCollisionTests' '-Dsurefire.failIfNoSpecifiedTests=false'
```

在 agent 目录执行 `.venv/Scripts/python.exe tests/problem_replay.py`。向受控的本地执行服务验证时，通过环境提供 CODINGSTAR_REPLAY_JUDGE_PORT 和 CODINGSTAR_REPLAY_JUDGE_TOKEN，并追加 `--sandbox`。回放使用模拟模型和内存 H2，实际 C++、Java 程序只在执行服务中运行。不要把私有模型回答或数据库配置写入测试文件。

在 front-end 目录运行 `npm test` 和 `npm run build`。启动本地 Vite 后执行 `node tests/replay-generation-error.cjs`，需要可用的 Playwright 和浏览器。

## 2026-12-13 验证记录

晚间复核补充了调用方规模、去重调整和证据时间顺序。已保存的生成器在真实沙箱回放两遍，各组长度均符合描述，两个位置声明与实际左移结果矛盾。回放原拒审回答时仍保持拒审。新增回归覆盖原规模、去重后改规模、非布尔状态、目标白名单和抽屉中文提示。最新 Agent 测试 176 项通过、5 项跳过，题库定向测试 77 项通过、2 项跳过，前端 52 项通过，浏览器回放与构建通过。

- 历史任务的六份审核回答在本地只读复核，识别三份单条超长、一份目标缺失和两份要求修改。未调用付费模型，未改写旧事件。
- Agent 共 180 项，175 项通过，5 项跳过，0 失败。题库定向测试共 76 项，74 项通过，2 个需额外环境的入口另行回放。前端 51 项通过，构建及抽屉浏览器回放通过。
- 额外环境的两个测试入口覆盖四个场景，全部通过，零跳过。隔离验证采用模拟模型、真实 Python Agent、题库服务、H2 和私有执行沙箱。8 组正式测试进入草稿，校验通过后只请求一次审核，未发布。另外验证了重复输入、上游不可用和样例长度错误。真实提供方的审核通过率和费用变化仍需用正常流量评估。
