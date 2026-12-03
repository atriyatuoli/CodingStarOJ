# CodingStarOJ 项目开发约定

需求讨论、实现与评审共用本目录。按本次修改涉及的行为选读。

| 修改内容 | 先看哪里 | 评审时确认什么 |
| --- | --- | --- |
| 新功能、跨服务取数、命名 | [服务职责与术语](architecture.md) | 谁拥有数据，哪个接口返回事实，字段表示题号还是主键 |
| Java 接口、数据写入、权限 | [接口与持久化](backend.md) | 事务内写了哪些列，哪个身份可以访问哪个对象 |
| 提交、判题、重测、榜单 | [评测与恢复](judging.md) | 重复消息、工作者退出、评测版本变更后能否得到正确结果 |
| Vue 页面、AI 功能、教练 | [前端与 Agent](clients.md) | 调用失败后页面如何处理，模型结果由谁验证 |
| 回归、发布、审计 | [验证与交付](verification.md) | 用什么环境验证了什么，哪些结论仍有条件 |

修改公开字段、评分规则或恢复语义时，在同一变更中更新对应约定及服务协议文档。依赖版本查 [Maven 父 POM](../back-end/CodingStarOJ/pom.xml)、[前端锁文件](../front-end/package-lock.json)和 [Agent 依赖清单](../agent/pyproject.toml)。启动与端口见[仓库 README](../README.md)。
