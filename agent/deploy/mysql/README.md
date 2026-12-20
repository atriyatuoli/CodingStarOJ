# 出题智能体 MySQL 开发环境

在仓库根目录使用 PowerShell。脚本操作项目开发虚拟机上的 Docker，需要能访问其管理端口。仅在可信隔离开发网络使用，勿向公网开放 2375。虚拟机需有 Compose 指定的 MySQL 8.4 镜像或可拉取该镜像。

```powershell
.\agent\deploy\mysql\deploy.ps1
Set-Location agent
.\.venv\Scripts\python.exe -m pip install --require-hashes -r requirements.lock
.\.venv\Scripts\python.exe -m unittest discover -s tests -p test_problem_agent.py -v
```

容器 codingstar-problem-agent-mysql 绑定 192.168.100.130 的 13306 端口。数据保存在 codingstar-problem-agent_data 卷。首次部署在本目录生成 .env，重复部署沿用凭据。妥善保管该文件，已初始化的卷不会因修改环境变量自动更换密码。脚本复制本容器的公开 CA 到 ca.pem。两份文件均不进入 Git。

应用使用 problem_agent 账号和同名库，首次连接创建 tasks 和 events 表。集成测试强制选择独立的 problem_agent_test 库并按随机请求键清理。测试与开发库共享开发账号，勿用于生产。MySQL 强制加密连接，客户端使用专属 CA 校验证书链，不做 IP 名称校验。

CLI 默认读取本目录配置。可使用 PROBLEM_MYSQL_HOST、PROBLEM_MYSQL_PORT、PROBLEM_MYSQL_PASSWORD 和 PROBLEM_MYSQL_CA 环境变量覆盖，CA 变量填写证书路径。部署到其他开发机时不要传递 root 密码给 Agent。
