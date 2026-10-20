# 网关与 Nacos 注册发现

对应 [IKP8JE](https://gitee.com/atriyatuoli/coding-star-oj/issues/IKP8JE)。业务继续由单实例核心承载，公开 `/api` 入口迁至 Spring Cloud Gateway，业务表及原有权限、结果包装保持原样。

## 应用和地址

| 应用 | 默认端口 | 注册服务名 | 用途 |
| --- | --- | --- | --- |
| Gateway | 8080 | `oj-gateway` | 前端统一入口，按 `lb://oj-core` 路由 |
| 业务核心 | 8082 | `oj-core` | 原有登录、题库、提交、竞赛和 AI 审核 |
| 判题执行 | 8081 | `oj-judge` | 继续使用 `execution-v1` 与独立执行令牌 |
| Python Agent | 8001 | 本项尚未注册 | 继续按原内部 HTTP 协议调用，注册发现由第 21 项实现 |

Windows 运行应用，虚拟机运行基础设施。核心和判题默认绑定 `127.0.0.1`；本阶段三个 Java 应用位于同一台 Windows 主机，向 Nacos 注册 `SERVICE_IP=127.0.0.1`，调用方也在该主机。将应用迁往其他机器时，应同时配置实际监听地址和调用方可达的注册 IP。Nacos 的虚拟机地址不作为 Java 应用的注册 IP。

前端 Vite 继续将 `/api` 代理至 `localhost:8080`。前端 Nginx 模板的上游为 `gateway:8080`，用于同一容器网络；Windows 应用配合前端容器时，需要按部署方式配置可达的网关上游。

## 兼容版本与基础设施

沿用 Java 21、Boot 4.0.8、Cloud 2025.1.3、Alibaba 2025.1.0.0 BOM。新增 Gateway / LoadBalancer 由 Cloud BOM 管理为 5.0.3，Nacos Java 客户端由 Alibaba BOM 管理为 3.1.1。服务端单独锁定 `nacos/nacos-server:v3.2.4`：该 GA 版本包含鉴权修复，通过本项真实注册和路由验证客户端兼容性。

依据：[SCA 版本关系](https://sca.aliyun.com/en/docs/2025.x/overview/version-explain/)、[Gateway WebFlux starter](https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux/starter.html)、[Nacos 3.2.4 发布说明](https://github.com/alibaba/nacos/releases/tag/3.2.4)、[Nacos Docker 部署](https://nacos.io/en/docs/v3.0/quickstart/quick-start-docker/)。

部署前已只读核实虚拟机为 4 核、约 7.6 GiB 内存，原运行容器合计约 1.1 GiB，根分区剩余约 27 GiB。Nacos 使用 1 GiB 内存上限、768 MiB 软预留、1 CPU 上限，JVM 堆为 256–512 MiB；限制 direct memory 与 metaspace，并采用适合本地演示启动的一级分层编译。低 CPU 配额下冷启动可能需要数分钟，以健康状态为准。

独立 Derby 持久化认证、命名空间等注册中心数据，不为 Nacos 修改业务 MySQL。`codingstar-nacos-data`、`codingstar-nacos-logs` 为独立命名卷；容器日志另设轮换限制。瞬时服务实例由应用连接维护，重启后重新注册；持久卷不等于永久保存在线状态，单节点也不构成高可用。

在虚拟机使用 [compose.yml](../infra/nacos/compose.yml) 和 [.env.example](../infra/nacos/.env.example)：

```sh
cd infra/nacos
cp .env.example .env
# 填入虚拟机私网 IP，并为三个认证变量生成独立随机值。
# NACOS_AUTH_TOKEN 可由 openssl rand -base64 48 生成。
docker compose --env-file .env up -d
docker compose ps
```

模板仅向指定私网接口发布 8848（SDK HTTP）、9848（SDK gRPC）及 18848（控制台）。客户端端口仍遵守主端口加 1000 的映射，不开放集群内部端口。首次进入 `http://<虚拟机私网 IP>:18848/` 后设置独立管理员密码，创建自定义 **ID** 为 `codingstar-dev` 的命名空间，再创建应用账号及角色，授权资源 `codingstar-dev:*:*` 的 `rw` 权限。命名空间显示名称与 ID 是不同字段。应用使用该账号，管理员账号只用于运维。

客户端、Admin API 和控制台认证均开启，JWT secret 与服务端 identity 值均无仓库默认秘密。新建实例、重建容器后的管理员登录和应用账号权限已单独核对。配置密码和 token 保存在本机忽略文件中，不放入注册元数据。

## Windows 启动

从后端根目录执行 `mvn clean verify`。按原模板准备私有 `server/src/main/resources/application-dev.yml`，再将后端 [.env.example](../.env.example) 复制为 `.env`，填入 Nacos 应用账号、判题令牌、Agent 令牌及 Docker 地址。`JUDGE_SERVICE_TOKEN` 在核心和执行进程中必须相同；`AI_AGENT_TOKEN` 对应 Agent 的私有配置。为 `GATEWAY_FORWARDING_TOKEN` 生成独立随机秘密，在网关和核心中保持一致，不能复用判题或内部事实令牌；未配置时网关拒绝启动。

Java 不会自动读取 `.env`。在三个终端分别导入同一份私有环境，再启动各自应用：

```powershell
foreach ($line in Get-Content -LiteralPath .env -Encoding UTF8) {
    $entry = $line.Trim()
    if ($entry -and -not $entry.StartsWith('#')) {
        $parts = $entry -split '=', 2
        if ($parts.Count -ne 2) { throw 'Invalid environment entry' }
        [Environment]::SetEnvironmentVariable($parts[0].Trim(), $parts[1].Trim(), 'Process')
    }
}

# 每个终端只选择下面一条命令
java -jar judge-service/target/judge-service-1.0-SNAPSHOT.jar
java -jar server/target/server-1.0-SNAPSHOT.jar
java -jar gateway/target/gateway-1.0-SNAPSHOT.jar
```

三个进程使用相同 `NACOS_SERVER_ADDR`、`NACOS_NAMESPACE`、`NACOS_GROUP` 与应用凭据，启用 `NACOS_ENABLED=true`。Python Agent 仍按其原有脚本独立启动。

核心通过 LoadBalancer 发现 `oj-judge`；发现模式忽略 `JUDGE_SERVICE_BASE_URL`，找不到实例即报错。核心和判题保留显式 `NACOS_ENABLED=false` 的旧直接连接模式，仅用于已有部署及回退。网关公开路由始终使用逻辑服务名，没有固定地址兜底，未启用按任意服务名自动生成公开路由。

## 请求与认证边界

- 只路由既有 `/api/**`、OpenAPI 和 Swagger UI 路径，保留请求体、Cookie、CSRF 头及多个 `Set-Cookie`。不添加自动写请求重试。
- `/internal/**`、`/api/internal/**` 及其规范化后的路径不经公开网关转发；使用 Spring 解析后的路径段忽略矩阵参数，`/api/internal;v=1/**` 同样拒绝。`/oj-core/**`、`/oj-judge/**` 等服务名路径也没有公开路由。
- 进入网关时清理 `X-Internal-*`、`X-User-*`、`X-Auth-*`、`X-Caller-*`、`X-Agent-*`、`X-Judge-*` 及外部代理身份头。现有业务权限仍以核心的 Cookie 会话和服务端业务检查为准。竞赛管理对无权限用户的 `404 CONTEST_NOT_FOUND` 契约保留。
- 清理后，网关依据 TCP 连接对端生成 `X-Internal-Client-IP`，附带独立 `X-Internal-Gateway-Token`。核心验证该秘密和唯一合法 IPv4/IPv6 地址后，通过 Servlet 请求包装提供来源，使现有登录限流继续按网关观察到的来源分桶；缺失、错误或重复凭据保留真实直连地址。标准代理头始终由 Spring `ForwardedHeaderFilter` 移除。该秘密不授予用户身份或内部事实访问权。当前不信任网关前方任意代理提交的来源头；Vite、Nginx 等前置代理仍按其连接地址计数，部署可信代理链时需要单独配置边界。
- 核心的 `/internal/**` 先验证 `X-Internal-Caller` 和该调用方对应的 `X-Internal-Token`。`service.internal.caller-tokens` 是调用方到秘密的映射；空 token、未知调用方、重复身份头均拒绝，比较使用常量时间 API。当前配置预留 `oj-core` 对应的 `INTERNAL_CORE_TOKEN`，后续事实接口增加明确授权的调用方；本项尚未迁移业务事实接口。
- 判题继续使用独立的 `X-Judge-Token` 和 `X-Judge-Protocol: execution-v1`，Agent 使用原 `X-Agent-Token`；通用调用方 token 不替代这些协议。
- 合法 `X-Request-Id` 在网关、核心响应和同步判题调用间传递；缺失或不安全的值重新生成。Servlet 使用 MDC 并在完成后清理，网关按 Reactor 请求记录。该标识只用于诊断。后台任务的持久关联及轮次、尝试观测在后续任务补齐。

网关无可用实例、连接断开返回 HTTP 503 与 `Result`；响应超时返回 504，未知公开路由返回 404，均保留关联标识。核心返回的业务错误原样透传。禁用 LoadBalancer 的额外缓存及重试，复用 Nacos 推送的实例列表。

进程存活使用各 Java 应用的 `/actuator/health/liveness`，依赖健康使用 `/actuator/health`，仅返回状态且包含 Nacos 连接指标；执行依赖就绪继续通过受令牌保护的原执行协议检查。教师查看 `/api/health` 时，发现模式显示逻辑地址 `lb://oj-judge`，直接模式显示原配置地址；匿名和学生仍只看到状态。正常探活不调用模型。现有真实模型能力探测仍由原有受控入口承担。

## 验证与回退

定向检查：

```powershell
mvn -B -pl server,gateway,judge-service -am "-Dtest=GatewayHttpTests,GatewayUnavailableHttpTests,GatewayForwardingHttpTests,InternalApiHttpTests,JudgeDiscoveryHttpTests,JudgeServiceClientTests,FrameworkCompatibilityTests,ExecutionControllerTests" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

[gateway_smoke.py](../scripts/gateway_smoke.py) 复用既有 [compatibility_smoke.py](../scripts/compatibility_smoke.py) 完成业务回放。只对连接一次性测试库的应用运行；教师、学生密码及内部测试 token 从环境读取，AI 使用受控 Agent HTTP 桩。`--replay-business` 会创建提交、竞赛和 AI 候选，需明确选择；本票的自动编排创建并清理一次性数据库，使用隔离 Redis 逻辑库和独立 Nacos 测试 group。

```powershell
python scripts/gateway_smoke.py --base-url http://127.0.0.1:18080 --core-url http://127.0.0.1:18082 --replay-business
```

2026-10-21 本地验收结果：

| 验证 | 结果 |
| --- | --- |
| `mvn -B clean verify` | 485 项：482 通过、3 项按原配置跳过，六个子模块与三个可执行包构建成功 |
| Python `unittest`、前端 `npm run build` | 119 项通过；TypeScript 检查及生产构建通过 |
| 真实 Nacos 注册与权限 | 网关、核心、执行在同命名空间及独立测试 group 注册；应用账号不能管理其他角色 |
| 网关公开与内部边界 | 登录、Cookie、关联标识及结果契约通过；伪造身份不提权，含矩阵参数的公开内部路由与直接内部缺失凭据均拒绝 |
| 来源与登录限流 | 两个真实 TCP 来源经网关保持独立限流桶；轮换伪造来源头不能逃逸，直接访问核心也不能凭伪造头改变来源 |
| 业务回放 | 真实 VM Docker 完成普通 C++17 与竞赛 Java21 判题；受控 Agent 生成候选后完成标程校验、教师审核、提升及榜单查询 |
| 故障与恢复 | 停止核心后返回 503 `Result`，网关存活；核心换端口重新注册后恢复路由与重新登录，无固定地址兜底 |
| 数据及清理 | 原库 16 张表的数据摘要及逻辑导出哈希前后一致，既有 API 映射和 SQL 未变；一次性库已删除，测试进程和端口已释放 |

真实模型调用、Milvus 检索、整题生成全流程及全部应用的容器化部署未在本项验收。Nacos 本身已按上述 Compose 在虚拟机部署；应用仍按 Windows 进程验证。Redis 共享会话与浏览器 CSRF 防护由第 04 项实现，本项只保留现有 Cookie 行为及相关头的透传。

本票未修改业务表及既有 SQL。回退时停止三个 Java 进程，正常撤销本票提交并重新构建，按此前方式在 8080 启动旧核心，保留业务数据和私有配置。Nacos 容器可独立停止，保留命名卷与凭据；不要覆盖业务数据库或重写远程 Git 历史。
