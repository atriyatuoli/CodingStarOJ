# CodingStarOJ

Vue 3 + TypeScript 在线判题平台，后端使用 Java 21、Spring Boot 和 Python AI Agent，支持竞赛、教师审核、AI 测试用例生成及 Milvus 知识检索。

当前采用三个独立运行的应用：

| 应用 | 目录 | 默认端口 | 职责 |
| --- | --- | --- | --- |
| 业务核心 `oj-core` | `back-end/CodingStarOJ/server` | 8080 | 登录、题目、竞赛、提交、评分、生成任务与审核 |
| 判题服务 `oj-judge` | `back-end/CodingStarOJ/judge-service` | 8081 | Docker 隔离编译运行、资源限制与可信指标 |
| AI Agent | `agent` | 8001 | 模型生成、校验流程与 Milvus 检索 |

`judge-api` 是核心与判题服务共享的协议模块。业务核心当前使用单实例部署；MySQL、Redis、Milvus 和 runner 镜像沿用已有基础设施。

- [微服务结构、启动与部署](doc/微服务重构与部署.md)
- [Gitee 仓库与 Git 协作](doc/Gitee仓库与Git协作.md)
- [本次验收记录](doc/微服务重构验收记录.md)
- [AI 测试用例 Milvus 接入](doc/AI测试用例Milvus知识库接入.md)
- [领域词汇表](CONTEXT.md)与[架构决策](docs/adr/0001-execution-service-boundary.md)

本地启动：先配置 `agent/.env`、后端私有的 `application-dev.yml` 以及 `deploy/microservices/.env`，再分别启动 `python -m codingstar_agent`、`scripts/start-judge.ps1`、`scripts/start-backend.ps1` 和前端 `npm run dev`。完整目录、命令及令牌配置见部署文档。
