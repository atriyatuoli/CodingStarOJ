# Boot 4 与 Cloud 兼容基线

对应 [Gitee IKP8JD](https://gitee.com/atriyatuoli/coding-star-oj/issues/IKP8JD)。核查与实施日期：2026-10-21；起点：`8ec043c`，分支：`refactor/microservices`。本票在上一票可运行的 Boot 3.5 版本上完成跨模块兼容升级。

## 锁定的依赖组合

| 组件 | 当前基线 | 验证范围 |
| --- | --- | --- |
| Java | 21 | 编译、单元测试、两个应用 JAR 启动 |
| Spring Boot | 4.0.8 | Maven reactor 与运行回归 |
| Spring Framework | 7.0.9 | Boot BOM 管理 |
| Spring Cloud | 2025.1.3 | BOM 解析；核心使用 `spring-cloud-starter` 5.0.3，保留启动时的兼容性检查 |
| Spring Cloud Alibaba | 2025.1.0.0 | BOM 解析与版本锁定；本票尚未启用 Nacos starter |
| MyBatis-Plus / MyBatis-Spring | 3.5.17 / 4.0.0 | Boot 4 starter、Mapper 编译与真实 MySQL 流程 |
| Jackson | 3.1.5 | Boot BOM 管理，应用的 JSON、Agent 和判题协议、Redis 序列化均迁移到 Jackson 3 |
| springdoc | 3.0.3 | 接口文档端点继续返回 OpenAPI 3.0.1 |
| Tomcat | 11.0.24 / Servlet 6.1 | Boot BOM 管理，HTTP 与 Cookie 会话重放 |
| Lombok / MapStruct | 1.18.46 / 1.6.3 | Lombok 依赖与处理器由 Boot BOM 统一；保留 `lombok-mapstruct-binding` 0.2.0 |
| Maven Compiler / Surefire | 3.14.1 / 3.5.6 | 与 Boot 4.0.8 官方 parent 的插件版本一致；测试引擎使用 BOM 管理的 JUnit 6.0.3 |

发布坐标已通过 Maven Central 的正式 POM 核实，构建实际解析上述 BOM。Cloud 2025.1.3 发布 POM 使用 Boot 4.0.8；Alibaba 官方将 2025.1 系列对应到 Boot 4.0 / Cloud 2025.1。BOM 锁定不代表 Nacos、Gateway 已联调；统一网关与服务发现属于后续 [IKP8JE](https://gitee.com/atriyatuoli/coding-star-oj/issues/IKP8JE)。

核对依据：

- [Boot 4.0.8 发布](https://github.com/spring-projects/spring-boot/releases/tag/v4.0.8)及[正式 BOM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-dependencies/4.0.8/spring-boot-dependencies-4.0.8.pom)。
- [Cloud 2025.1.3 发布 POM](https://repo.maven.apache.org/maven2/org/springframework/cloud/spring-cloud-dependencies/2025.1.3/spring-cloud-dependencies-2025.1.3.pom)及[官方兼容关系](https://spring.io/projects/spring-cloud/)。
- [Alibaba 版本对应表](https://sca.aliyun.com/en/docs/2025.x/overview/version-explain/)。
- [MyBatis-Plus Boot 4 starter](https://baomidou.com/en/getting-started/install/#spring-boot4-starting-from-3513)与 [springdoc 对应关系](https://springdoc.org/#what-is-the-compatibility-matrix-of-springdoc-openapi-with-spring-boot)。
- [Boot 4 迁移指南](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide)。

## 迁移过程与行为保留

1. 先增加公开 JSON 与旧 Redis 数据的兼容检查，在 Boot 3.5 上通过；保存只读业务库基线，并用一次性数据库重放原流程。
2. 切换 Boot 4、Cloud BOM、MyBatis-Plus Boot 4 starter 和 springdoc 3。过渡期间临时保留 `spring-boot-jackson2`，迁移应用与测试的 JSON 调用，再验证接口、Agent 和判题协议。
3. 缓存迁移到 Spring Data Redis 的 `JacksonJsonRedisSerializer`，验证旧数据可读与类型白名单后，移除临时 Jackson 2 Boot 模块。最终源码不再调用 Jackson 2 databind/core API。

`com.fasterxml.jackson.annotation` 仍是 Jackson 3 官方沿用的注解包。核心 JAR 的 Swagger 等第三方依赖仍带入部分 Jackson 2 库，由 Boot BOM 管理为 2.21.5；没有强行排除第三方仍需要的库，也没有保留废弃的 Boot Jackson 2 自动配置模块。

MVC 应用使用 `spring-boot-starter-webmvc`，MVC 测试使用 `spring-boot-starter-webmvc-test`；测试的 `AutoConfigureMockMvc`、JDBC 自动配置引用迁移到 Boot 4 的模块包名。应用仍按原 `java -jar` 方式运行，不修改控制器路由、DTO 字段、SQL、Mapper XML 或领域规则。

### JSON 和错误契约

继续使用 `Result` 包装、数字型 Long ID、ISO 本地日期时间、枚举名称及原有空值表示；大于 JavaScript 安全整数范围的 Long 也保持数字编码。OpenAPI 保留 `springdoc.api-docs.version=OPENAPI_3_0`。

实际新增测试捕获了 Jackson 3 将 `{"confirm":null}` 从旧版的 `false` 改为反序列化异常的差异。在保留的 Boot 3.5 Jackson 库上复核旧行为后，两应用设置官方的 `spring.jackson.use-jackson2-defaults=true`，继续由业务规则拒绝未确认发布，避免改变错误语义。这一设置使用 Jackson 3 运行时。既有的额外客户端字段、数值枚举及字符串 ID 输入处理也有兼容断言。

判题应用另外保留 `fail-on-unknown-properties=true`；核心和执行服务仍按原有规则校验请求、返回状态码和错误包装。重放覆盖无效枚举、空源码、非法路径 ID、退出后的 401，以及 Cookie 的 `/` Path、HttpOnly 和 SameSite=Lax。

### 缓存与判题消息

Redis 缓存通过 Jackson 3 builder 保留原类型包装、字段可见性和日期数组表示；`com.example.pojo` 与 `java.util` 的类型白名单继续生效。固定的旧缓存 JSON 可还原提交的类型、日期和枚举；白名单外的类型仍被拒绝。实际 API 连续读取题目详情与列表，检查缓存命中前后的响应一致。

Jackson 3 不再允许构造后修改 mapper/factory。判题应用提供带独立消息限制的 `JsonMapper.Builder`，继续应用 Boot 的配置 customizers；核心的判题客户端使用独立响应 `JsonFactory` 创建解析器，不修改公共 API 的 mapper。原消息字节上限、32 层嵌套限制、鉴权、并发、超时及取消处理保持原意。已有协议测试验证超过 Jackson 默认字符串长度的 Base64 编译产物仍可解码。

## 验证记录

下列命令分别从后端根、前端根和 Agent 根执行：

```powershell
mvn -B clean verify
npm run build
python -m unittest discover -s tests -v
```

聚焦的框架和缓存检查从后端根执行：

```powershell
mvn -B -pl server -am "-Dtest=FrameworkCompatibilityTests,RedisSerializationCompatibilityTests" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

| 检查 | 本次结果 |
| --- | --- |
| Java reactor | 461 项：458 通过，3 项需要显式启用的真实环境测试跳过；0 失败、0 错误；两个可执行 JAR 打包成功 |
| Vue 类型检查与生产构建 | 通过，保留既有大包提示 |
| Python Agent | 119 项通过 |
| Boot 3.5 / Boot 4 HTTP 对比 | 同一套重放的 15 项检查均通过；C++17、Java21 经真实执行服务和 VM Docker 得到 ACCEPTED；AI 桩候选经真实标程、草稿与教师晋升通过 |
| 原业务数据与源码基线 | 原库 16 表摘要、关键关系及逻辑数据导出 SHA-256 前后一致；12 个控制器映射、原 SQL 和 Mapper XML 哈希不变 |
| 清理与运行边界 | 本次测试进程已停止，一次性 MySQL 库已删除；Redis 测试缓存沿用隔离逻辑库及既有 TTL；判题 JAR 不含 MySQL、MyBatis 核心或 Redis 运行时依赖 |

HTTP 重放复用 `scripts/compatibility_smoke.py`，包括登录、题目与缓存、输入错误、C++17 普通提交、AI 输入候选、草稿与教师晋升、ICPC 竞赛创建与发布、报名、Java21 竞赛提交、榜单、退出。脚本的配置与运行步骤见[过渡说明](framework-transition.md#构建与流程重放)；本票沿用一次性空 MySQL 库和独立空 Redis 逻辑库，运行日志与数据库摘要仅保存在根 `.runtime/implement-ticket-02/`。

真实模型、Milvus 检索、整题生成全流程、Nacos/Gateway 联调与 Compose 容器部署未在本项实测；AI 输入候选由受控 HTTP 桩返回，Java 侧校验与标程执行单独验证。3 项跳过的 opt-in 测试与另外运行的 HTTP/Docker 重放分别计数。

## 回退

本票没有数据迁移，原业务库不参与会写入的兼容重放。回退时先停止升级后的核心及判题进程，在当前重构分支正常撤销本票提交并执行 `mvn clean verify`，再沿用原私有连接与启动方式运行 Boot 3.5 的两个应用；避免两个核心同时执行任务恢复。不要重置或覆盖业务数据库，也不要改写此前已经清理的 Git 历史。
