# 用户公开资料边界

对应 [IKP8JG](https://gitee.com/atriyatuoli/coding-star-oj/issues/IKP8JG)。本阶段仍在 `oj-core` 中运行登录和用户资料提供方，为后续迁出用户服务建立调用契约。

## 当前调用关系

```mermaid
flowchart LR
    Browser[浏览器] --> Gateway[Gateway]
    Gateway --> Leaderboard[公开榜单 API]
    Leaderboard --> Directory[UserProfileDirectory]
    Directory --> Local[LocalUserProfileDirectory]
    Local --> UserDB[(oj_user)]
    Service[持有调用凭据的内部服务] --> Internal[内部批量资料 API]
    Internal --> Directory
```

榜单 Mapper 只读取有效参赛者 ID，昵称由用户领域的 `UserProfileDirectory` 批量补全。当前使用进程内提供方，避免单体内部通过 HTTP 调用自身；用户服务迁出时，由远程适配器实现相同接口，并通过服务发现调用下述内部契约。远程适配器需按 200 个 ID 分批，任一批失败都应使整次查询失败。

现有题库、提交服务没有直接读取用户表；它们通过 `UserService.requireCurrentUser()` 获取当前请求身份，此处不新增用户查询或改变已有响应。用户认证代码中的 `UserMapper` 保留在用户领域。其他领域的表归属、数据库账号授权及服务部署按后续 Ticket 迁移；本项没有完成全部跨领域 SQL 拆分。

## 内部 HTTP 契约

`POST /internal/v1/users/profiles/batch`，直连 `oj-core` 的内部地址。沿用 `InternalApiFilter` 校验：

```http
Content-Type: application/json
X-Internal-Caller: oj-core
X-Internal-Token: <INTERNAL_CORE_TOKEN>

{"userIds":[7,99,7]}
```

`INTERNAL_CORE_TOKEN` 必须从私有环境配置注入；空配置禁用该调用方。Cookie、`X-User-Id` 和 `X-User-Role` 不构成内部认证。Gateway 拒绝 `/internal/**` 及 `/api/internal/**`，即使浏览器传入有效内部凭据也不能访问。该接口不依赖浏览器 CSRF Token。

成功响应沿用 `Result`，按首次请求顺序返回并去重：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "profiles": [{"userId": 7, "nickname": "公开昵称"}],
    "missingUserIds": [99]
  }
}
```

- `userIds` 必须是数组，最多 200 项，每项为非空正整数；重复项计入请求大小。空数组返回两个空列表，不查询数据库。输入错误返回 400，凭据错误返回 401。
- `profiles` 只包含关联结果所需的用户 ID 和昵称；数据库也只投影 `id,nickname`，不读取密码散列、用户名、角色或登录信息。
- 存在的用户即使昵称为 `null`、空字符串或空白，也属于 `profiles`；`missingUserIds` 只表示已确认不存在的用户。
- 数据库不可用时返回 HTTP 503、`code=503`、`message="User profiles unavailable"`、`data=null`，不返回部分结果，不把故障写成缺失用户，不向客户端返回数据库诊断信息。

## 榜单兼容性与权限

榜单在全局计分、排序和分页前获取全部有效参赛者的当前资料；本地提供方按 200 个 ID 分批执行查询，超过一页的参赛者不会被截断。当前没有昵称缓存，修改后下一次查询立即反映新昵称。

昵称为空或用户确实不存在时，参赛者与成绩保留，显示固定占位“选手”；不使用用户名、用户 ID 或学号作为占位。公开榜单继续只暴露昵称、成绩和不透明 `rowToken`，资料接口的 `userId` 不进入榜单响应。改昵称不会改变同场竞赛的行标识。

资料查询失败会使榜单返回 503，不以全员占位掩盖故障。草稿、取消和赛前的公开榜单仍先返回 404，不先获取用户资料。公开资料不包含授权信息，不能用于判断角色、登录状态或竞赛报名资格；这些判断继续使用现有认证身份和业务校验。

## 验证

在 `back-end/CodingStarOJ/` 执行：

```powershell
mvn -pl server -am '-Dtest=UserProfileHttpTests,LeaderboardServiceImplTests' '-Dsurefire.failIfNoSpecifiedTests=false' test
mvn package
```

HTTP 契约测试覆盖认证、敏感字段、缺失资料、空昵称、请求上限和依赖故障；榜单测试覆盖昵称更新、匿名占位、稳定行标识与现有计分规则。真实环境回放应使用独立临时数据库，通过 Gateway 验证题目、提交、竞赛、榜单和 AI 审核，并直接验证内部资料接口。不要在业务库中删除用户或修改表结构来模拟故障。
