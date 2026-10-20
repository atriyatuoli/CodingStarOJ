# CodingStarOJ

本仓库包含 Java 后端、Vue 3 前端和 Python AI Agent 的源码、测试、构建文件及公开配置模板。开发代理配置、工作流记录、私有运行配置、密钥和构建产物只保留在本地。

| 目录 | 内容 |
| --- | --- |
| `back-end/CodingStarOJ/` | Java 21、Spring Boot 4.0.8、Spring Cloud 2025.1.3 与 Maven 后端 |
| `front-end/` | Vue 3、TypeScript 与 Vite 前端 |
| `agent/` | Python 3.11+ AI 工作流、Milvus 检索与知识语料 |

## 模块与分支

| 模块 | 职责 |
| --- | --- |
| `pojo` | 实体、枚举、DTO 与响应数据 |
| `common` | 公共结果、异常、配置与判题工具 |
| `server` | 业务 API、权限、题目、竞赛、提交、评分和 AI 任务审核 |
| `judge-api` | 微服务重构分支中的内部编译运行协议 |
| `judge-service` | 微服务重构分支中的独立 Docker 判题服务 |
| `judge-runner` | Docker 判题运行环境 |

`main` 保留业务基线，`refactor/microservices` 包含独立判题服务的重构。业务核心当前保持单实例。Python Agent 独立运行；MySQL、Redis、Milvus 和 Docker 节点通过环境变量配置。

## 构建与测试

需要 Java 21 和 Maven。从 `back-end/CodingStarOJ/` 运行：

```powershell
mvn clean verify
```

后端运行配置参考 `server/src/main/resources/application-dev.yml.example`。复制为同目录的 `application-dev.yml`，通过环境变量配置数据库密码和 Redis 密码；私有文件已被忽略。

当前依赖组合、升级适配、验证与回退见 [Boot 4 兼容基线](back-end/CodingStarOJ/docs/framework-baseline.md)。此前的 API 契约、只读数据核对与流程重放步骤保存在 [Boot 3.5 过渡说明](back-end/CodingStarOJ/docs/framework-transition.md)。

前端从 `front-end/` 运行：

```powershell
npm ci
npm run dev
# 类型检查与生产构建
npm run build
```

前端开发服务默认端口为 `5173`，`/api` 代理到 `http://localhost:8080`。

Python Agent 使用标准库运行，从 `agent/` 启动：

```powershell
Copy-Item .env.example .env
# 修改 .env 中的模型接口、模型名称及私有令牌
.\start-agent.ps1
```

也可以将 `.env.example` 中的变量导出到进程环境后，运行 `python -m codingstar_agent`。单元测试命令为 `python -m unittest discover -s tests`。Milvus 配置与知识导入命令见 [Agent 说明](agent/README.md)。

## 微服务重构分支的启动

构建后，在不同终端分别启动：

```powershell
# 判题服务，默认端口 8081
java -jar judge-service/target/judge-service-1.0-SNAPSHOT.jar
```

```powershell
# 业务核心，默认端口 8080
java -jar server/target/server-1.0-SNAPSHOT.jar
```

启动前，在两个进程的环境中设置同一个随机 `JUDGE_SERVICE_TOKEN`。核心通过 `JUDGE_SERVICE_BASE_URL` 连接判题服务，通过 `AI_AGENT_BASE_URL` 和 `AI_AGENT_TOKEN` 连接外部 AI Agent。

判题服务通过 `JUDGE_DOCKER_HOST` 连接 Docker 节点，并使用 `codingstaroj/judge-runner:java21-cpp17` 镜像。现有隔离开发环境若使用非回环地址的 HTTP Docker API，需要显式设置 `JUDGE_DOCKER_ALLOW_INSECURE=true`。数据库和服务令牌均通过私有环境设置，不写入提交。

## Docker 构建

从仓库根目录构建前端和 Agent：

```powershell
docker build -f front-end/Dockerfile -t codingstaroj/frontend .
docker build -f agent/Dockerfile -t codingstaroj/agent .
```

前端容器默认监听 `8080`，将 `/api/` 转发到同一 Docker 网络中的 `core:8080`。Agent 默认监听 `8001`，运行时通过 `--env-file agent/.env` 注入配置。根 `.dockerignore` 排除了私有配置和开发产物。

## 发布范围

Git 仅跟踪上述三个项目及根目录的 `.gitignore`、`.gitattributes`、`.dockerignore` 和 `README.md`。真实 `.env`、私有 Spring 配置、证书、IDE 配置、`.agents` / `.agnets`、`.ai-workflow`、本地文档、运行日志和构建目录均被忽略。新增配置应提供不含真实密码、令牌或私人服务地址的示例文件。
