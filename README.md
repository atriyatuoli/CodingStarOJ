# CodingStarOJ Java 后端

本仓库发布 `back-end/CodingStarOJ/` 的 Java 源码、测试、构建文件和公开配置模板，以及必要的根目录仓库配置。前端、Python Agent、开发代理配置、工作流记录和私有运行配置保留在本地。

## 模块与分支

| 模块 | 职责 |
| --- | --- |
| `pojo` | 实体、枚举、DTO 与响应数据 |
| `common` | 公共结果、异常、配置与判题工具 |
| `server` | 业务 API、权限、题目、竞赛、提交、评分和 AI 任务审核 |
| `judge-api` | 微服务重构分支中的内部编译运行协议 |
| `judge-service` | 微服务重构分支中的独立 Docker 判题服务 |
| `judge-runner` | Docker 判题运行环境 |

`main` 保留业务基线，`refactor/microservices` 包含独立判题服务的重构。业务核心当前保持单实例。AI Agent、MySQL、Redis 和 Docker 节点作为外部服务配置。

## 构建与测试

需要 Java 21 和 Maven。从 `back-end/CodingStarOJ/` 运行：

```powershell
mvn clean verify
```

后端运行配置参考 `server/src/main/resources/application-dev.yml.example`。复制为同目录的 `application-dev.yml`，通过环境变量配置数据库密码和 Redis 密码；私有文件已被忽略。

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
