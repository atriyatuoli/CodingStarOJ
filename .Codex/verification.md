# 验证与交付

| 改动涉及 | 执行位置 | 验证方式 |
| --- | --- | --- |
| Java 单模块逻辑 | back-end/CodingStarOJ | 定向运行实际包含测试类的模块，例如 `mvn -pl common -am "-Dtest=OutputComparatorTests" "-Dsurefire.failIfNoSpecifiedTests=false" test`，核对目标类执行数 |
| Java 跨模块契约 | back-end/CodingStarOJ | 同时覆盖调用方、服务实现与相关 HTTP 测试；完整 reactor 验证用 `mvn verify`。部分题库和提交回归在 contest-service/src/test |
| Vue 页面与接口 | front-end | 用锁文件安装依赖 `npm ci`；运行 `npm test`、`npm run build`，按受影响身份检查实际路由和失败状态 |
| Python Agent | agent | 在已安装 requirements.lock 的环境运行 `python -m unittest discover -s tests`；协议变更同时验证对应 Java 客户端 |
| MySQL 并发与回滚 | 隔离的 InnoDB 测试库 | 记录实际隔离级别，用独立连接控制先后顺序；核对锁等待、最终字段及失败后的关联行。检查测试是否因环境变量缺失而跳过 |
| Docker 沙箱或消息恢复 | 隔离的执行节点或队列环境 | 先跑受控测试，再验证真实编译运行或队列停启。Docker 实测开关见 [DockerJudgeLiveTests](../back-end/CodingStarOJ/judge-service/src/test/java/com/example/judge/docker/DockerJudgeLiveTests.java) |

## 一个可复查的并发修复

OJ-001 的验收关注四个结果：改标题与换标签均保留；并发归档后标签编辑返回 403；两次合法全量替换最终形成同一请求的完整集合；第二个标签写入失败后主表和关系表一起回滚。记录最终 UPDATE 的 SET 列和实际测试的数据库版本，便于以后修改 Mapper 时复查。

## 提交说明

写清受影响的入口和调用方、变更前后可观察的差异、实际运行的命令和结果。修改状态机、表结构或执行协议时，补充旧数据、重复交付及回退条件。审计结论附文件和方法；需要数据量、隔离级别或部署拓扑才能触发的问题，列出条件。测试结果注明失败与跳过数，便于评审者判断覆盖范围。
