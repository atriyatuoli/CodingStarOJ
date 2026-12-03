# 独立用户服务（Ticket 06）

用户服务 `oj-user` 负责注册、登录、退出、当前账号、CSRF 令牌和内部用户资料。`oj-core` 继续负责题目、竞赛、提交和 AI 任务，通过内部 HTTP 接口获取用户资料和当前角色。前端仍请求相对路径 `/api/...`，无需修改登录协议。

| 应用 | 默认端口 | 数据归属 |
| --- | --- | --- |
| `gateway` / `oj-gateway` | 8080 | 无业务表；`/api/auth/**` → `oj-user`，其余公开 API → `oj-core` |
| `user-service` / `oj-user` | 8084 | `oj_user`，独立运行账号，仅四种 DML 权限 |
| `server` / `oj-core` | 8082 | 除 `oj_user` 外的业务表，包含题目评测版本；不能访问 `oj_user` |
| `judge-service` / `oj-judge` | 8081 | 编译和运行，无业务数据库 |

`web-support` 仅共享 Servlet 安全、会话和异常处理代码，不包含用户 Mapper 或 JDBC 依赖。`server` 不依赖 `user-service` 模块。用户表留在原 MySQL 数据库，既有用户 ID、用户名、昵称、密码哈希和角色无需复制或重新编号。后续其他业务服务拆分继续收紧其表权限。

## 先迁移和授权，再启动应用

需要 Java 21、Maven、Python 3 和已有的 MySQL 命令行客户端。以下命令从 `back-end/CodingStarOJ/` 执行。先停止旧应用入口和写操作，等待已受理任务完成；按现有备份流程对原库进行一致性备份，并记录用户数据核对摘要。保留本次切换前的 `server`、`gateway` JAR 作为回退版本。

```powershell
Copy-Item scripts/migration.env.example .env.migration
# 在本机填写数据库地址、迁移账号和两个专用运行账号的随机密码（至少 20 字符）
python scripts/user_service_database.py migrate --env-file .env.migration
python scripts/user_service_database.py grant --env-file .env.migration
python scripts/user_service_database.py verify --env-file .env.migration
mvn clean package
```

`.env.migration` 已被忽略，只交给迁移命令，不导入应用进程。`migrate` 显式执行既有幂等 `schema.sql`，不自动运行 `data.sql`，可以重复执行。仅在新建的隔离演示库中追加 `--seed-demo`，不要对已有业务库播种演示数据。该入口不创建数据库，不承担备份恢复；数据库需预先存在。

`grant` 只允许命名为 `codingstar_*` 的两个不同专用账号；会重置这两个账号的权限，再按表授予 `SELECT/INSERT/UPDATE/DELETE`。不能填管理员或其他项目共用的账号。已有账号的密码不会被重置，填写的密码必须与其现有密码一致。账号 host 可通过 `APP_DB_ACCOUNT_HOST` 收紧到 Windows 应用主机地址；MySQL 端口由虚拟机网络策略限制。

`verify` 使用运行账号实际执行所属表查询和零行更新，并确认跨域的查、增、改、删均因表权限被拒绝；同时核对授权表集合完全符合归属，没有 DDL、数据库级权限、角色继承或转授权能力。运行服务的 `spring.sql.init.mode` 均为 `never`，不需要管理员或建表权限。

## 启动和检查

将根后端 `.env.example` 复制为私有 `.env`，填写两组 JDBC URL、上述运行账号密码、Redis、Nacos、网关转发凭据、内部调用凭据和判题/Agent 连接信息。两组 JDBC URL 指向同一业务库；两个应用必须使用同一 Redis 数据库、`SESSION_REDIS_NAMESPACE` 和会话超时配置。

在四个终端分别运行：

```powershell
.\scripts\run-service.ps1 user-service
.\scripts\run-service.ps1 judge-service
.\scripts\run-service.ps1 server
.\scripts\run-service.ps1 gateway
```

脚本按字面读取 `.env`，不执行其中的命令，并激活 `runtime` profile，避免误用旧的 IDE 私有开发配置。单独构建用户服务可运行 `mvn -pl user-service -am package`。应用启动后检查：

```powershell
Invoke-RestMethod http://127.0.0.1:8084/health
Invoke-RestMethod http://127.0.0.1:8084/actuator/health/liveness
Invoke-RestMethod http://127.0.0.1:8084/actuator/health/readiness
Invoke-RestMethod http://127.0.0.1:8080/api/health
```

用户 readiness 同时检查数据库和 Redis，liveness 不触发模型或业务任务。Nacos 中应出现同一 namespace/group 下的 `oj-user`、`oj-core`、`oj-judge`、`oj-gateway`。浏览器通过原前端注册、登录并查看当前账号，进行一次提交，退出后重放旧 Cookie 应得到 401。账号功能通过用户服务完成，提交与权限检查通过业务核心完成。两端重启后，同一有效 Redis 会话仍可使用。

## 服务协作与故障行为

共享会话仍只保存版本和用户 ID 等稳定标量。Cookie 名称 `JSESSIONID`，路径 `/`，`HttpOnly`、`SameSite=Lax`；HTTP 开发环境按现状运行，HTTPS 部署设置 `SESSION_COOKIE_SECURE=true`。登录更换会话 ID 和 CSRF 令牌；用户服务签发的当前 CSRF 令牌可用于核心服务写请求，退出在 Redis 中使双方会话失效。

核心每次携带有效会话的请求都通过 `GET /internal/v1/users/{userId}/identity` 读取当前角色，不缓存旧权限；确认用户不存在时返回 `404 / USER_NOT_FOUND`，核心注销该会话。服务断连、发现失败、无实例、超时或无效响应统一为 503，保留会话以便恢复后继续使用，不把故障当作匿名身份。

榜单继续使用 `POST /internal/v1/users/profiles/batch`，仅返回 `userId/nickname` 和明确缺失 ID；超过 200 人自动分批。身份接口含权限所需的用户名和角色，与公开展示资料分开，两者均不返回密码哈希。响应不完整或重复时整个查询返回 503，不显示部分榜单。

内部请求使用 `X-Internal-Caller: oj-core` 与配置的 `INTERNAL_CORE_TOKEN`，不转发浏览器 Cookie 或伪造身份头。网关禁止公开访问 `/internal/**` 和 `/api/internal/**`。发现模式只使用 Nacos 实例，不回退到固定地址；本机独立调试才使用 `NACOS_ENABLED=false` 和 `USER_SERVICE_BASE_URL`。核心 HTTP 请求有连接、响应体读取超时和响应大小上限。

用户服务默认在 Redis 中共享用户名和来源 IP 的失败计数。副本使用同一会话命名空间和限流阈值；计数按 TTL 过期，Redis 不可用时登录返回 503。隔离开发环境可用 `LOGIN_COUNTER_STORE=memory` 选择进程内计数。使用 Nginx 时，以 `GATEWAY_TRUSTED_PROXY_ADDRESSES` 配置网关直接连接的代理地址，Nginx 用 `$remote_addr` 重写 `X-Real-IP`。

联调同时修复了管理题目列表的缓存重读失败：不可变集合写入时保留根类型信息，仍使用原反序列化白名单。`problemList` 缓存改用 `codingstar:cache:v2:` 前缀，跳过旧格式的不可读条目；旧条目按原 TTL 自然过期，不清空 Redis，也不改变会话 namespace。其他缓存继续兼容旧格式。

## 阶段回退，保留切换后的新数据

此阶段没有删除列、改写密码或分库复制。回退使用同一最新数据库，不用旧备份覆盖切换后新增的用户和提交。

1. 暂停网关入口，停止接收新写操作，等待或妥善暂停正在运行的任务。停止当前 `server` 和 `user-service`，避免新旧核心同时消费任务。
2. 由迁移管理员创建专门的临时回退账号，按对应回退版本所需的业务表逐表授予四种 DML，包含 `oj_user`；不授予 DDL、数据库级权限或转授权。正常的 `codingstar_core` 权限保持不变。这个回退账号只交给旧核心，不能交给当前核心。
3. 使用切换前保留的旧核心和旧网关 JAR，指向同一最新数据库、原 Redis 会话 namespace 和注册环境；显式设置 `spring.sql.init.mode=never`。旧核心通过该临时账号提供原账号路由；停止新网关后再启动旧网关。判题应用可继续使用原版本。
4. 复核切换后创建的账号仍能登录、新提交仍可查询、旧会话和权限行为正确后恢复入口。若需再次切到新版本，重复停写切换，改回两个受限运行账号，通过当前 `verify` 检查，并停用临时回退账号。

旧包尚未内置 `REDIS_*` 变量映射，回退时须显式传入 Redis 连接。已导入私有运行环境，并另设 `ROLLBACK_DB_USERNAME`、`ROLLBACK_DB_PASSWORD` 后，可用下列覆盖配置启动保存的旧核心（实际 JAR 路径按本机备份位置填写）；旧网关继续沿用相同 Nacos 和转发凭据：

```powershell
$env:SPRING_PROFILES_ACTIVE = 'runtime'
$env:SPRING_APPLICATION_JSON = @{
    spring = @{
        datasource = @{ url = $env:CORE_DB_URL; username = $env:ROLLBACK_DB_USERNAME; password = $env:ROLLBACK_DB_PASSWORD }
        data = @{ redis = @{ host = $env:REDIS_HOST; port = [int]$env:REDIS_PORT; password = $env:REDIS_PASSWORD; database = [int]$env:REDIS_DATABASE } }
        sql = @{ init = @{ mode = 'never' } }
    }
} | ConvertTo-Json -Depth 6 -Compress
java -jar .\private-backup\server-before-user-extraction.jar --server.port=8082
```

该覆盖配置仅用于旧核心进程；切回新版前从启动终端移除 `SPRING_APPLICATION_JSON`，避免旧账号覆盖新版的受限数据源。

只有确认存在数据损坏并评估新增数据的保全方案后才做备份恢复；常规应用版本回退无需恢复数据库。切换前后对比用户 ID、用户名、昵称、密码哈希、角色以及业务行数/摘要，不将实际账号数据或备份写入仓库。
