# Redis 共享会话与浏览器请求保护

对应 [第 04 项 IKP8JF](https://gitee.com/atriyatuoli/coding-star-oj/issues/IKP8JF)。当前部署仍为一个 `oj-core`，经 Gateway 访问；Windows 运行应用，虚拟机提供 Redis、MySQL 和 Nacos。

## 会话契约

使用 Boot 4 管理的 Spring Session Redis。网关保持无状态，透传 Cookie、`X-CSRF-TOKEN` 和响应中的 `Set-Cookie`，由 Servlet 业务应用读取 Redis 会话并验证业务权限。

| 项目 | 约定 |
| --- | --- |
| Cookie | `JSESSIONID`，`Path=/`，`HttpOnly`，`SameSite=Lax`，不设置 Domain 或持久化 Max-Age |
| HTTPS | 设置 `SESSION_COOKIE_SECURE=true`；本地 HTTP 开发默认 false |
| Redis 前缀 | `codingstar:session:v1`；通过 `SESSION_REDIS_NAMESPACE` 隔离环境 |
| 空闲超时 | `SESSION_TIMEOUT_MINUTES`，默认 720 分钟；会话访问续期，Redis TTL 及 Spring Session 判断过期 |
| 身份属性 | `codingstar.auth.version="1"`、`codingstar.auth.userId="正整数的十进制字符串"` |
| 序列化 | 独立的 Jackson 3 JSON 序列化器；Spring Security 模块处理 CSRF 状态并限制类型；不用业务缓存序列化器或 JDK 对象序列化 |
| 其他状态 | Spring Session 的创建时间、最后访问时间、空闲时长；Spring Security 的会话绑定 CSRF token |
| 登录 / 注册 | 失效旧会话，创建新 ID，写入最小身份；原 CSRF token 随旧会话失效 |
| 退出 | 删除 Redis 中的原会话并过期会话 Cookie；重放旧 Cookie 无法恢复登录 |

`common.auth.SessionIdentity` 定义身份读写契约。用户名、昵称、角色、密码哈希和 Java 业务对象都不写入会话。当前核心每个带身份的请求从自己的用户表取得现时角色；删除账号或取消有效角色后原会话失效。数据库或 Redis 不可用时不能使用缓存角色放行，请求返回 503；不降级到本地会话。

未知版本、非法 ID 或旧的 `CODINGSTAR_CURRENT_USER` 对象均不能建立身份。升级前的内存会话无需迁移，用户重新登录，业务表和原业务数据无需变更。

后续拆分的 Servlet 服务须复用身份契约与会话序列化配置，使用同一环境的 Redis database、前缀、Cookie 和空闲超时配置；跨服务的当前用户事实通过所属服务接口取得，不能直接读其他服务的表。Python Agent 和判题执行服务继续使用独立服务凭据。

## 浏览器协议

1. 首次写请求前，带凭据调用 `GET /api/auth/csrf`。
2. 接口返回 `Result`，其中 `data` 为 `{ "headerName": "X-CSRF-TOKEN", "token": "..." }`，并按需创建匿名会话 Cookie。响应禁止缓存。
3. 对 `/api/**` 下的 POST、PUT、PATCH、DELETE 等非安全方法，在同一会话下添加返回的请求头。登录、注册、退出同样需要校验。
4. 登录、注册和退出成功后重新获取 token。token 只保存在页面内存，不写 localStorage；刷新页面时重新获取。
5. 缺少、错误、过期或属于旧会话的 token 返回 HTTP 403 和 `Result(code=403,message="CSRF token missing or invalid")`。前端清理 token，提示重试；不自动重放写操作，避免重复提交或发布。

Spring Security 保留默认的 XOR token 处理。每次返回的掩码可能不同，不能通过比较响应 token 字符串判断是否换了会话。

前端所有业务请求继续集中在 `front-end/src/api/client.ts`，并发写请求共享一次 token 获取。登录已成功时，后续 token 预取失败不会把登录显示成失败；下一次写请求仍须成功取得 token。401 会清除前端身份及 token。

CORS 只允许 `CORS_ALLOWED_ORIGIN` 列出的显式来源，默认 `http://localhost:5173,http://127.0.0.1:5173`，允许凭据及必要的 CSRF、幂等、关联请求头；配置通配符会使启动失败。跨来源预检和实际请求都经过 Spring Security 的 CORS 处理。SameSite 是额外防护，不能代替 CSRF 校验。

内部路由独立验证服务凭据，不因浏览器携带 `X-Internal-*`、`X-User-*` 等头而跳过 `/api/**` 的 CSRF 或业务授权；Gateway 继续清除这些伪造头并阻断内部入口。

## 运行与验证

沿用 [网关与 Nacos 启动配置](gateway-discovery.md)。为核心提供现有私有 MySQL、Redis 连接配置；同一环境的会话配置必须保持一致，不将密码、Cookie 或 token 写入版本库。

在 `back-end/CodingStarOJ/` 执行：

```powershell
mvn test
python scripts/session_smoke.py --base-url http://127.0.0.1:8080
```

冒烟脚本从本机环境变量 `SMOKE_STUDENT_PASSWORD` 取得测试学生密码，只进行登录、退出和被拒绝的请求，不写业务数据。使用现有 `student` 测试账号，避免对真实用户运行。

在 `front-end/` 执行：

```powershell
npm test
npm run build
```

新增测试使用 Node 内置运行器和已有 TypeScript 编译器，无新增测试依赖。Java HTTP 测试覆盖 token 获取、登录退出轮换、显式来源、身份伪造、账号删除及当前权限、身份存储故障；固定时间的 Servlet 协议测试覆盖空闲超时前 1ms、到期时刻和到期后 1ms。

真实环境验收还需在隔离测试数据上完成：保留同一 Cookie 和 CSRF 状态，顺序停止核心、换端口启动，通过 Nacos 与 Gateway 恢复 `/api/auth/me`，再验证退出及过期；切断该测试核心的 Redis 连接，确认读取身份和受保护写请求返回 503，恢复后原会话仍可用。不能仅凭 MockMvc 测试认定 Redis 持久化与网关链路已验证。

2026-10-21 已完成上述真实验收：使用独立临时数据库、Redis database 和唯一会话前缀，经真实 Nacos、Gateway 与 Redis 验证核心从 18082 顺序切换到 18083，原 Cookie 和 CSRF 状态继续有效；受控 TCP 代理断开测试核心的 Redis 连接时返回 503，恢复后无需重新登录；退出重放和真实一分钟空闲过期均被拒绝。原业务库数据核对一致，临时数据库及测试进程已清理，现有基础设施持续运行。

本次 Java 全模块 `mvn package` 为 496 项通过、3 项按原配置跳过，Python Agent 119 项通过，前端 6 项请求/身份行为测试与构建通过。真实 C++17、Java21 判题及竞赛榜单通过，AI 候选生成与审核使用受控 HTTP 桩；真实模型和 Milvus 检索未在本项验证。浏览器检查确认退出失败时显示可重试提示并保留用户，重试成功后返回登录页。规范及 Spec 两路审查均无遗留发现。

## 部署边界

共享会话只解决身份保存。当前核心还有本地异步任务、启动恢复逻辑和本地限流器，尚不支持运行多个核心实例。本阶段通过顺序重启验证恢复，不启用核心多副本，也不将会话共享等同于完整的任务隔离和分布式限流。

参考：[Spring Session Redis 集成](https://docs.spring.io/spring-session/reference/guides/boot-redis.html)、[Spring Security CSRF](https://docs.spring.io/spring-security/reference/7.0/servlet/exploits/csrf.html)、[Spring Security Jackson 支持](https://docs.spring.io/spring-security/reference/features/integrations/jackson.html)。
