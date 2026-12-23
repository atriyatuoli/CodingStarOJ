# AI 测试用例的 Milvus 知识库

AI 测试输入生成现已接入虚拟机 `192.168.100.130:19530` 上的 Milvus。知识由项目内的 UTF-8 Markdown 文件维护，Milvus 使用内置 BM25 函数生成稀疏向量并建立倒排索引，使用 Chinese analyzer 分词，无需额外部署 embedding 模型或新增 Python 依赖。

这是基于词项相关性的 RAG，适合边界值、溢出、前缀和、最短路等明确术语。它不等同于基于 embedding 模型的语义检索；检索质量取决于知识内容和词项匹配，后续可按实际需要扩展混合检索。

## 生成流程

```text
题目标题、题面、输入说明、约束和补充要求
  → Milvus 中文 BM25 检索
  → 相关片段去重、来源分散及上下文截断
  → Planner → Generator → 确定性校验与去重 → 独立 Reviewer
  → 按需 Repair 与再次审核
  → Java 权威校验 → 标程执行与对拍 → 教师审核与发布
```

一次请求只检索一次，同一批资料随请求传给 Planner、Generator、Reviewer 和 Repair。检索消耗计入原有工作流 deadline，不占用 LLM 调用次数。知识片段以独立的 `retrievedKnowledge` JSON 数据字段传入，系统提示要求其只作为参考，不能覆盖题面、InputSpec 或审核规则。

检索请求不包含 `existingSummary`、隐藏输入哈希、样例答案或候选输入。知识导入只读取专用知识目录，不扫描业务数据库和标程。请只向该目录添加经过人工整理的通用规则与经验；不要放入凭据或未公开试题的隐藏数据。

## 已配置的知识内容

当前 collection 为 `codingstar_test_knowledge_v1`，包含 4 份文档、14 个片段：

| 文件（位于 `agent/knowledge/test-cases/`） | 内容 |
| --- | --- |
| `01-quality-rules.md` | 合法性、答案来源、分类与覆盖计划、边界阈值 |
| `02-numbers-arrays.md` | 整数与溢出、数组、前缀和、浮点精度 |
| `03-graphs-dp.md` | 图形状、最短路、并查集、动态规划、二分 |
| `04-strings-structures.md` | 字符串、栈队列、多组输入与状态清理 |

新增文档使用 `# 文档标题`、`## 知识主题` 等 Markdown 标题组织内容。导入器按标题分节，再按最多 1200 字符、100 字符重叠切分。每个片段保存主键、标题、相对来源、内容版本及正文；Milvus 自动计算 BM25 稀疏向量。

同步使用稳定主键 upsert 更新文档，所有写入成功后再删除已移除的片段。同步前校验完整语料，空目录会被拒绝，避免误清空。导入最多 128 个文件、2 MiB 原文及 2000 个片段。该同步器管理整个专用 collection，不应将其他用途的数据放入同一个 collection。

## 配置与维护

本机 `agent/.env` 已启用 RAG 并配置 Milvus 凭据。示例配置保存在 `agent/.env.example`，真实密码只保存在被 Git 忽略的本地文件中。

| 配置 | 默认值 | 含义 |
| --- | --- | --- |
| `RAG_ENABLED` | `false` | 是否启用检索；本机已设为 `true` |
| `RAG_SYNC_ON_START` | `true` | Agent 启动时同步项目知识 |
| `MILVUS_URI` | 示例中为 `http://192.168.100.130:19530` | Milvus REST 地址 |
| `MILVUS_TOKEN` | 无 | `用户名:密码` |
| `MILVUS_COLLECTION` | `codingstar_test_knowledge_v1` | 专用知识 collection |
| `MILVUS_TIMEOUT_SECONDS` | `3` | 在线检索超时，上限 10 秒；同步管理操作单次上限 30 秒 |
| `RAG_TOP_K` | `4` | 最多引用片段数，范围 1–8；同一文档最多 2 个片段 |
| `RAG_MAX_CONTEXT_CHARS` | `6000` | 检索正文字符预算，范围 500–12000 |
| `KNOWLEDGE_DIR` | `agent/knowledge/test-cases/` 的绝对路径 | 可选自定义知识目录 |

在仓库根目录运行以下命令；脚本复用已有 `.env` 加载逻辑，并自动切换到正确目录：

```powershell
# 修改 Markdown 后立即同步，无需重启生成服务
& .\agent\start-agent.ps1 -Action sync-knowledge

# 预览中文检索结果、来源与分数
& .\agent\start-agent.ps1 -Action search-knowledge -Query '最短路 不可达 图的连通性'

# 启动 Agent，默认会同步知识
& .\agent\start-agent.ps1
```

Milvus 暂时不可用、返回非法结果或未命中时，工作流继续使用题面与 InputSpec 进行生成、审核和确定性校验。数据库故障不会被伪装成检索命中。

## 引用与审计

Agent 在 `_meta.retrieval` 返回以下信息；Java 严格校验后保存到现有调用审计，查询任务时作为 `knowledgeRetrieval` 返回，因此无需新增数据库字段：

```json
{
  "version": "milvus-bm25-v1",
  "mode": "BM25",
  "status": "HIT",
  "durationMs": 46,
  "contextChars": 924,
  "sources": [
    {
      "id": "kt_111111111111111111111111",
      "title": "整数范围与溢出",
      "source": "02-numbers-arrays.md",
      "revision": "aaaaaaaaaaaaaaaa",
      "score": 5.0
    }
  ]
}
```

`status` 可为 `DISABLED`、`HIT`、`EMPTY`、`UNAVAILABLE`。只有 `HIT` 可以有引用。审计不保存检索查询或知识正文；未知字段、重复来源主键、越界预算及矛盾状态会被 Java 拒绝。旧任务没有该字段时仍可查询。

前端在“AI 出题”面板展示可展开的知识引用、文档来源及版本。`EMPTY` 和 `UNAVAILABLE` 显示相应提示。知识引用是整个生成任务所用的参考资料，不表示某条候选已被知识库证明正确。

## 验证范围

- Python：119 项测试通过，覆盖同步、更新与旧片段清理、故障降级、UTF-8/响应限制、上下文预算、全部角色接收资料、哈希隔离及原有工作流。
- Java：完整 `mvn test` 共 436 项，失败与错误为 0，按条件跳过 2 项；相关两个测试类也单独通过，共 35 项。
- 前端：`npm.cmd run build` 通过；浏览器使用隔离的 API 测试数据验收引用展开及降级提示。
- 真实 Agent + Milvus + 当前模型 API 联调通过，产生 3 条已审核候选，状态 `COMPLETED`，知识检索约 46 ms。测试结果保存在本机 `.runtime/milvus-deployment/rag-live-result.json`。

上述真实联调覆盖到 Python 工作流，没有运行 Java 标程沙箱或发布正式用例。当前模型网关不支持 HTTP `seed` 参数，真实联调使用默认空随机种子。

参考：[Milvus 全文检索](https://milvus.io/docs/full-text-search.md)、[Chinese analyzer](https://milvus.io/docs/chinese-analyzer.md)。
