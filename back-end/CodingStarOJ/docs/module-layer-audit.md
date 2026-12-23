# 后端模块分层检查

2026-12-23 对父 POM 的 13 个模块检查了请求处理、业务决策与数据库访问的实际调用关系。题库、提交、竞赛三个服务中，原先的 15 个直接访问 JDBC 的类及 9 个拼接 SQL 片段的类均已迁移。三个服务沿用现有进程、公开接口和表结构。

## 各模块现状

| 模块 | 实际调用关系与待拆分位置 |
| --- | --- |
| `coach-service` | 对话、练习权限、会话及运行授权由 Controller 调用服务。对话、会话、任务和执行记录的持久化由 Mapper 负责。 |
| `assignment-service` | 教师、学生、内部限制查询均经 AssignmentService 和实现类访问 Mapper，用户与题目信息通过客户端获取。 |
| `user-service` | 教练学生查询已走 CoachStudentDirectoryService 和 UserMapper。auth、identity、profile 按功能分包，认证服务和本地目录实现承担业务层职责。仅目录组织有差异。 |
| `problem-service` | 题目生成事件流由 ProblemStageStreamService 检查归属和教师身份。AI 任务、评测变更、竞赛占用与诊断通过各自 Mapper 读写。 |
| `submission-service` | LeaderboardQueryService 读取榜单进度和回放。重判、评测轮次、派发、榜单事件和诊断使用 Mapper。 |
| `contest-service` | ContestChangeCoordinator 管理竞赛变更事务。LeaderboardProjectionStore 管理榜单快照、重建与重放。持久化查询和诊断已移到 Mapper。 |
| `judge-service` | 执行请求交给 SandboxExecutionService，资源状态由 ExecutionResourceController 直接读 DockerExecutionClient。没有本地关系库持久化需求，无需 Mapper。 |
| `gateway`、`common`、`web-support` | 分别负责路由和过滤、公共能力、Web 支撑，无需整套业务三层。 |
| `pojo`、`judge-api`、`service-clients` | 分别存放模型、执行契约、跨服务调用适配器，无需整套业务三层。 |

教练和作业共用逻辑库，按运行账号隔离。核对 5 份 Mapper XML，均只引用各自负责的表。教练的 12 张表包含历史评审表 `oj_coach_review`，保留已有记录，网站没有对应的读写入口。作业服务负责 4 张表。部署、验证和回退见[作业与教练部署说明](student-coach.md#部署与试点)。

本机旧启动文件 `scripts/start-backend.ps1` 和 `deploy/microservices/compose.yaml` 仍引用已移除的 `server` 单体模块。当前使用[分服务启动脚本](service-runtime.md)，本次未迁移这两个旧入口。

## 三个服务的拆分结果

表中数字按生产 Java 类计数。同一类中的多个 SQL 片段只计一次。现有 MyBatis-Plus 类型安全的筛选和更新条件仍可以在服务中构造，直接 SQL、行锁、分页和数据库时间写入统一由 Mapper 负责。

| 服务 | 直接 JDBC 类，修改前 → 后 | Mapper 外手写 SQL 片段类，修改前 → 后 | 主要持久化入口 |
| --- | ---: | ---: | --- |
| 题库 | 6 → 0 | 5 → 0 | AiTaskMapper、AiGenerationLogMapper、ProblemEvaluationChangeMapper、ProblemUseMapper、AiRuntimeMapper |
| 提交 | 5 → 0 | 4 → 0 | JudgeTaskMapper、SubmissionMapper、RejudgeRequestMapper、SubmissionEvaluationChangeMapper、LeaderboardEventMapper、SubmissionDiagnosticsMapper |
| 竞赛 | 4 → 0 | 0 → 0 | ContestMapper、ContestOperationMapper、LeaderboardProjectionMapper、LeaderboardDiagnosticsMapper |

### 维护时应保留的行为

- 题库按题号锁定题目，再锁定启用的标程版本和测试点。跨题操作按主键升序加锁。AI 调用前后复核任务归属、租约和截止时间。
- 提交在同一事务里记录榜单事实并推进比赛序号。进度和回放按可重复读快照取数。重判使用原有轮次和批次游标，重复投递不能重置判题进度。
- 竞赛写入前复核租约持有者和版本令牌。榜单重建后，旧代次的重放和进度更新不能覆盖新快照。
- 需要重新获取数据库当前值的查询显式刷新 MyBatis 本地缓存。跨服务 HTTP 与消息调用保留在业务或调度组件。按领域分包的 Store 和 Coordinator 继续负责本地事务或流程编排。

## 首轮验收

在独立的 MySQL 8.4.8 测试库运行三服务及 Maven 依赖测试，默认事务隔离级别为 REPEATABLE READ。共 801 项，792 项通过、9 项按环境开关跳过、0 项失败。测试结束后移除了临时账号与测试库。另有 2 项分层静态检查通过。

- 8 项 MySQL 用例覆盖 AI 任务进程中断和并发领取、元数据锁等待及事务回滚、使用旧快照重判时的容量约束。
- H2 与 HTTP 回归覆盖竞赛题目占用、评测变更、榜单事件重放、最近提交可见性和生成历史分页。
- 使用开发虚拟机的 MySQL、Redis、Nacos 和 RabbitMQ，临时启动网关、用户和三个业务服务。题目列表、竞赛列表与详情、榜单、师生最近提交均返回 200。AI 生成历史对教师返回 200，对学生返回 403。验收后已退出测试会话并停止这五个临时实例。
- 9 项跳过用例需要独立的判题、Agent 回放、Redis 或多语言自测环境，补测结果见下文。

## 补测与故障恢复

上轮 9 个跳过项中，Agent 诊断按 3 种响应运行，判题恢复按 2 种语言运行。展开后共 12 个用例，全部通过。判题服务只监听本机回环地址，关闭 Nacos 注册，使用独立的 Docker 资源标记和用例目录。Redis 使用随机键前缀。

| 补测入口 | 通过数 | 观察结果 |
| --- | ---: | --- |
| JudgeServiceLiveTests、ProblemGeneratorLiveTests | 3 | 通过真实判题接口编译和运行支持的语言，验证生成器的确定性、大输入和错误处理 |
| DurableAiTaskHttpTests | 4 | 真实 Python Agent 连接本地模拟供应商，异常响应产生教师诊断，正常用例经 Docker 验证后进入教师审核，题目仍为草稿 |
| LiveSelfRunTests、SelfRunStoreTests | 2 | 多语言自测、Redis 幂等与并发准入、过期工作者隔离 |
| ProblemSolutionServiceImplTests、JudgeRecoveryHttpTests | 3 | Python 标程验证，以及 C17 和 Python 3 提交到最终判定 |

另一次消息与榜单定向回归运行 93 项，全部通过，包含新增的 16 项投递测试。3 组新测试使用 H2、真实 Mapper 和受控 AMQP 通道。修复前，跨序号复用同一事件 ID 会触发唯一键异常，并导致消息重复入队。修复后，冲突消息回滚并拒收，后续合法事件可以继续推进。相同事件重复投递仍按幂等处理，临时存储故障仍可重投。

新增的 16 项测试又用 JUnit 连续执行 3 次，各轮均通过。重新打包后，已核对竞赛服务可执行 JAR 中的投影实现与编译结果一致。

### 独立 RabbitMQ 恢复演练

在虚拟机用独立 RabbitMQ 4.3.7 容器和数据卷运行判题派发演练。受理、派发和落库使用实际的 SubmissionDispatchStore、JudgeDispatchRelay、Mapper 和隔离的 H2 事务。仅重建测试内的服务对象，未重启整个提交服务 JVM。

1. 停止临时队列实例后提交合成请求。申请按原幂等键重放成功，满额请求被拒绝，已受理任务保持等待派发且执行次数为零。
2. 恢复实例并等到发布确认，再次停止和启动。读取持久消息，校验协议版本、任务 ID、提交 ID 和轮次。
3. 注入任务更新失败，检查公共进度和任务状态一起回滚。消息实际重新入队。恢复写入后，任务变为 READY，提交变为 QUEUED。
4. 再次投递同一消息，验证接收时间和尝试次数不变，队列最终为空。首次脚本没有等待注入消息的发布确认，队列清空断言失败。补齐确认和队列状态等待后，换用全新实例复测通过。

两次临时队列及独立卷均已删除，原共享队列保持运行。已关闭临时判题实例，测试标记下无残留判题容器。以上结果按运行批次分别统计。Agent 回放未调用付费模型，未进行生产压测。

## 复查命令

在 `back-end/CodingStarOJ` 运行下面的命令。静态测试检查三个服务的 Controller 依赖、直接 JDBC、常见手写片段和 XML 到 Mapper 的方法映射。它只能识别列出的源码模式。实际权限、锁、事务与重放要结合 Java 集成测试。竞赛模块的测试依赖题库和提交，使用 `-am` 一起构建。

```powershell
python -m unittest discover -s scripts/tests -p test_service_layers.py
mvn -pl contest-service -am "-Dtest=JudgeDispatchRelayTests,AiTaskRelayTests,LeaderboardEventConsumerTests,LeaderboardProjectionHttpTests" "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -pl contest-service -am test
```

以下命令可在全部模块中查找相同模式。

```powershell
Select-String -Path pom.xml -Pattern '<module>'
rg -n -g '*/src/main/java/**/*Controller.java' 'import .+\.mapper\.[A-Za-z]+Mapper;|JdbcTemplate' .
rg -l -g '*/src/main/java/**/*.java' -g '!**/mapper/**' 'JdbcTemplate|JdbcClient|JdbcOperations|\.prepareStatement\(' . | Sort-Object
rg -l -g '*/src/main/java/**/*.java' -g '!**/mapper/**' '\.(last|setSql|inSql|apply)\(\s*\x22' . | Sort-Object
```
