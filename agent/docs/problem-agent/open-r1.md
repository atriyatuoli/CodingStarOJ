# Open-R1 题面语料

来源为 [Open R1 团队的 Codeforces 数据集](https://huggingface.co/datasets/open-r1/codeforces/tree/fbe3f6e903ee854eec2e69e9d96d0306cde59baf)，数据集标注 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)。导出文件内保留来源、版本、原题链接和修改说明。保留原始语言，未翻译和补写题解。

在仓库根目录运行 `python agent/tools/clean_open_r1.py`。实测环境使用 PyArrow 26.0.0 和 requests 2.31.0。脚本固定版本与分片结构，首次联网按 Range 读取 Parquet 页脚和目标列。如果服务器拒绝 Range 或返回区间不符，停止导入。重跑优先复用 .runtime/open-r1 下校验通过的列缓存。

输出位于 agent/data/open-r1，已排除 Git 跟踪。

- codeforces-lt2000.parquet 保存题面、输入输出、原始公开样例、样例说明、原有题解、难度、原始和规范标签、比赛元数据、同题编号及链接。采用 Zstandard 压缩。
- excluded.csv 逐题记录排除原因，每题只计首项命中。剔除无评分、评分不低于 2000、交互、无输入、必需字段缺失、明显损坏的样例、测试集同源和精确重复题。允许合法的空输出。
- report.json 记录分片字节数、哈希、难度及标签分布。projected_bytes 是成功构建语料所需的有效区间字节合计，不计探测、重试或协议开销。

按 ID、别名及规范化题面与输入输出三项完全相同的记录合并。测试集仅读 ID 和别名，用于隔离同源题。未做近义改写检测。文本以 NFC 规范化，清理控制字符，转换成对的三重和六重美元分隔符。review_fields 标记仍有可疑分隔符的字段。抽取知识时应先复核相应字段。题解存在仅说明原字段非空，不保证完整性。

本批 9556 条训练记录保留 5176 道，含 3262 份非空题解，9723 组公开样例，37 道含待复核分隔符。未包含完整评测数据、生成测试、选手提交和模型推理语料。未写入 MySQL 或 Milvus。
