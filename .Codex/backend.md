# Java 接口与持久化

## 请求、返回和权限

- Controller 负责 HTTP 绑定、角色要求和响应，Service 校验对象归属、状态及业务条件，Mapper 表达本服务的查询与更新。DTO 表达允许调用者提供的数据，VO 只包含该身份可见的信息。
- 新增写接口时分别检查会话身份、CSRF 和对象级授权。提交者取自服务端会话。学生读提交详情和最近提交时，测试点只返回已评测数和通过数，cases 为空数组，运行消息仅保留判定摘要。教师可查看逐点详情。
- 修改错误时同时核对 HTTP 状态、Result.code、message 及前端分支。缺失对象和隐藏他人提交均可能返回 404；元数据接口拒绝编辑归档题返回 403。保留各入口已有优先级。
- 列表先确定可见集合与筛选语义，再计算总数和分页。使用稳定的排序次序，如 created_at、id；列表使用摘要投影，详情按需取测试点。前端分页参数与服务端上限一起核对。

## 事务与 SQL

- 在能表达完整业务操作的 Service 方法划定事务。若操作根据最新状态决定可写性，以锁定行作判断，并让主表与关联表写入共用事务。
- 局部编辑显式列出允许更新的列。题目元数据按 problem_key 执行锁定读，检查 archived，按主键只写 difficulty 和 updated_at，再整组替换 oj_problem_tag。并发修改标题应保留双方结果。
- 对“同一动作只能成功一次”的业务，复用幂等键与数据库唯一约束。相同键重放要比较业务载荷；不同内容沿用现有冲突语义。
- 涉及表结构时同步核对新库建表、旧库迁移、运行账号权限和历史数据验证。修改索引先看查询谓词、排序、真实执行计划。部署步骤见[迁移演练](../back-end/CodingStarOJ/docs/migration-rehearsal.md)。

参考实现见[元数据写入](../back-end/CodingStarOJ/problem-service/src/main/java/com/example/problem/service/impl/ProblemMetadataServiceImpl.java)、[提交接口实现](../back-end/CodingStarOJ/submission-service/src/main/java/com/example/submission/service/impl/SubmissionServiceImpl.java)和[共享会话](../back-end/CodingStarOJ/docs/shared-session.md)。

## 查询与迁移验收

AI 用例任务受理要同时检查用户的活跃任务数及该用户在当前题目的活跃任务数。两条查询共用 (user_id, status, problem_id) 索引。新增此类索引时同时验证新库、已有表和重复执行迁移；用含已完成任务的样本检查 EXPLAIN 的实际 key。

返回多条提交及测试点时，先按权限确定提交 ID 集合，再一次读取关联测试点并逐项裁剪隐藏输出。题库管理列表批量读取标签和难度；难度从当前表读取，以免命中旧摘要缓存。管理端创建、更新和恢复题目时，响应所需的元数据在命令事务内装配。

多实例登录默认使用 Redis 共享用户名和来源 IP 两个失败计数，并以 TTL 到期。登录成功只清用户名计数；计数服务故障时返回 503。各实例使用相同的会话命名空间与登录阈值。仅隔离的单实例开发环境可显式设置 LOGIN_COUNTER_STORE=memory。
