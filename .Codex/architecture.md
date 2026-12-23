# 服务职责与术语

| 业务事实 | 写入归属 | 其他模块如何使用 |
| --- | --- | --- |
| 账号、身份、角色 | user-service | 业务服务从共享会话和内部身份接口取得当前用户 |
| 题面、标签、标程、测试点、评测版本 | problem-service | 浏览走目录接口，评分读取已绑定的评测版本 |
| 报名、竞赛窗口、赛题可见性、榜单投影 | contest-service | 比赛提交调用准入接口，题库读取比赛隐藏状态 |
| 提交源码、任务轮次、测试点结果、最终裁决 | submission-service | 榜单和教练通过内部接口或事件消费所属事实 |
| 编译、运行与容器回收 | judge-service | 调用方使用 judge-api 执行协议；执行结果由提交服务评分 |
| 作业、成员、题目关联和操作审计 | assignment-service | 独立读写四张作业表，向教练提供学生与题目的实时限制 |
| 教练会话、授权和任务 | coach-service | 经作业服务核验限制。Python Agent 处理辅导步骤，教练服务决定能否执行和交付 |

新增能力时先确定最终写入者。公开 HTTP 入口由 Gateway 路由；跨服务查询沿用 service-clients 或现有内部协议。共享 pojo 中存在某个 Entity，并不赋予其他服务直接写它的权限。依赖分析要区分 Maven 运行时依赖与 test scope，竞赛模块承载部分跨服务回归。

| 用词 | 代码中的含义 |
| --- | --- |
| 题号、题目主键 | 字符串 problemKey 对应 oj_problem.problem_key；数值主键对应 oj_problem.id。公开提交请求中的 problemId 接受字符串题号。新增字段在映射边界标清类型。 |
| 提交、任务、尝试 | 提交是用户交付的源码；判题任务关联一次提交及轮次；尝试是 worker 对该任务的一次执行。故障续跑可能产生新尝试。 |
| 版本、轮次 | 评测版本标识题目数据与资源限制；轮次区分初评和后续重测。 |
| 状态、裁决、分数 | status 描述生命周期，verdict 描述结论，分数依赛制计算。展示和统计分别读取对应字段。 |
| 竞赛提交、教师试做 | 比赛准入时记录参赛身份。榜单依据受理时的试做标志和赛制计分。 |

边界变更先对照[题库与竞赛协议](../back-end/CodingStarOJ/docs/problem-contest-boundary.md)、[提交事实协议](../back-end/CodingStarOJ/docs/submission-facts.md)及[教练服务说明](../back-end/CodingStarOJ/docs/student-coach.md)。

## 代理后的客户端地址

前端 Nginx 用 TCP 对端地址重写 X-Real-IP。部署时把实际边缘代理的对端 IP 配置到网关 GATEWAY_TRUSTED_PROXY_ADDRESSES（逗号分隔；按网关观察到的地址配置）。仅受信的直连代理可提供单个数字 IP。其余请求及异常头使用网关自身观察到的对端地址；向用户服务转发前清除外部传入的内部认证与地址头。多层代理需先核实每一跳的地址来源。
