# Gitee 仓库与 Git 协作

当前远程仓库为 [atriyatuoli/coding-star-oj](https://gitee.com/atriyatuoli/coding-star-oj)。本地统一从 `E:\CodingStarOJ` 管理 Git，前端、Java 模块、Python Agent、部署配置和文档都在同一个仓库。

## 本次已建立的结构

- `main`：重构前的基线，包含当前已有功能与 Milvus 接入。
- `refactor/microservices`：本次微服务重构分支。
- `baseline/pre-microservices-20261020`：带说明的基线标签，指向 `5259d22`，便于对照和创建回退分支。
- `origin`：`https://gitee.com/atriyatuoli/coding-star-oj.git`。
- 重构任务采用该仓库的 Gitee Issues；规范见 `docs/agents/issue-tracker.md`。

查看状态：

```powershell
git status --short --branch
git remote -v
git log --oneline --decorate -8
git diff main...refactor/microservices --stat
```

工作区里已有的临时审计、SQL、响应及截图草稿不属于这次重构提交，不会为了获得干净状态而删除或覆盖。

## 创建并关联远程仓库

这一步你已完成。以后为已有本地项目创建 Gitee 仓库时，在网页选择“新建仓库”，填写归属与名称，按需要选择可见性；创建空仓库可避免与本地历史产生额外的初始提交。

复制 HTTPS 地址，然后在本地仓库根目录添加远程。当前项目已经添加 `origin`，不要重复执行 `remote add`：

```powershell
# 仅当 git remote -v 没有 origin 时执行：
git remote add origin https://gitee.com/atriyatuoli/coding-star-oj.git
```

只有需要更正地址时才执行：

```powershell
git remote set-url origin https://gitee.com/atriyatuoli/coding-star-oj.git
```

远程若已有其他人或网页创建的提交，先 `git fetch origin` 并检查分支历史，合并后再正常推送；不要强制覆盖。可参考 [Gitee 的远程仓库操作指南](https://gitee.com/opensource-guide/git-tutorial/commands/git-repo-management.html)。

## 首次推送

2026-10-20 已成功推送 `main`、`refactor/microservices` 与基线标签。首次推送的命令如下；之后可用 `git branch -vv` 核对跟踪状态：

```powershell
git push -u origin main
git push -u origin refactor/microservices
git push origin baseline/pre-microservices-20261020
```

HTTPS 认证由本机 Git 凭证管理器处理。若认证失败，在你自己的终端重试并按 Gitee 提示完成认证；不要把密码或访问令牌拼进远程 URL、提交记录或聊天消息。仓库地址配置正确不等于代码已经上传，推送成功后可在 Gitee 分支列表核对最新提交。

## 后续开发流程

1. 在 Gitee Issues 创建任务，写清问题、范围、验收条件和验证命令，取得真实 Issue 编号。
2. 从最新 `main` 创建功能分支，例如 `feature/123-submission-dispatch`。
3. 修改后先检查 `git diff`、运行受影响模块的测试，再按明确路径暂存；使用简洁的祈使句提交，如 `judge: extract sandbox execution service`。
4. 推送分支，在 Gitee 创建 `refactor/microservices` → `main` 的 Pull Request，关联真实 Issue，描述行为变化及验证结果。
5. 审核通过后合并。当前重构分支没有自动合并到 `main`。

日常提交示例：

```powershell
git diff
git add path/to/changed-file
git diff --cached
git commit -m 'server: handle judge service timeout'
git push
```

私有 `.env`、数据库配置、密钥、`target/`、`node_modules/`、`dist/` 和 `.runtime/` 不进入版本管理。发布前也要检查新增文件及历史记录是否带有凭据，不能只依赖文件名忽略规则。

## 安全对照基线

查看差异和某个历史文件：

```powershell
git diff baseline/pre-microservices-20261020..refactor/microservices --stat
git show baseline/pre-microservices-20261020:back-end/CodingStarOJ/pom.xml
```

需要验证旧版本时，可以从标签创建独立工作树，原来的修改保留：

```powershell
git worktree add ../CodingStarOJ-baseline -b verify/pre-microservices baseline/pre-microservices-20261020
```

旧版本仍连接同一数据库，验证时不要同时启动两个业务核心。已共享的提交需要撤销时优先创建反向提交，避免重写远程历史。
