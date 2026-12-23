# 题库净化与“我的提交”独立页面实施计划

建议保存位置：`doc/我的提交独立页面实施计划.md`

> 本计划已根据当前仓库代码核对。当前处于计划模式，尚未创建文件。以下内容可直接作为后续实现模型的执行说明。

## 一、目标与固定决策

### 1.1 完成后的效果

- 题库只负责题目浏览、搜索、筛选、收藏和解题进度展示，不再显示提交列表或提交数量。
- 主导航增加“我的提交”，进入独立页面 `/submissions`。
- 学生和教师均只能在该页面看到自己的提交。
- 支持完整历史记录的服务端分页，以及题目编号、语言、评测结果筛选。
- 保留已有提交详情页 `/submissions/:id`，从列表进入后可返回“我的提交”。
- 页面具备加载、失败重试、空结果、刷新和移动端适配。

### 1.2 不允许自行改变的范围

| 项目 | 本次决定 |
|---|---|
| 前端框架 | 使用现有 Vue 3、TypeScript、Vue Router，不使用 React |
| 页面风格 | 沿用现有浅色主题、按钮、面板和结果徽章，不做全站重设计 |
| 我的提交范围 | 当前用户全部历史，包括普通练习和比赛提交，不额外排除教师自己的测试提交 |
| 教师权限 | 新列表仅查本人；现有教师查看他人提交详情的权限保持不变 |
| 分页方式 | 服务端分页，默认每页 20 条，可选 20、50、100 条 |
| 题目筛选 | 按题目公开编号精确匹配，例如 `a-plus-b`，不支持标题模糊搜索 |
| 自动更新 | 列表采用手动刷新，不新增轮询；详情页现有轮询保留 |
| 新增依赖 | 不新增前端组件库、分页库或后端分页插件 |
| 不做的功能 | 全平台提交管理页、统计图表、导出、批量操作、删除提交 |

这里的“完整历史”指可以通过分页访问全部符合条件的记录，不是一次下载全部记录。

## 二、实施前必须理解的现状

### 2.1 前端现状

- `front-end/src/pages/ProblemListPage.vue` 同时请求题目和提交记录。
- 页面中存在 `submissions` 状态、提交时间格式化函数、提交数量指标以及底部提交列表。
- 教师看到“最近提交”，学生看到“我的提交”。
- `front-end/src/router.ts` 已存在 `/submissions/:id`，没有提交列表路由。
- `front-end/src/App.vue` 管理主导航。
- `front-end/src/api/client.ts` 中的 `listSubmissions()` 调用 `GET /api/submissions`。
- `front-end/src/components/VerdictBadge.vue` 已提供结果徽章，应直接复用。
- `front-end/src/main.ts` 实际加载 `styles.css` 和 `styles-light.css`；不要把样式写进未加载的 `styles-new.css`。

### 2.2 后端现状

后端包根目录：

`back-end/CodingStarOJ`

涉及模块：

- `pojo`：DTO、VO、实体、枚举。
- `server`：Controller、Service、Mapper、测试。

现有行为：

- `SubmissionController` 提供提交创建、详情和最近提交列表。
- `SubmissionServiceImpl.listRecent()`：
  - 学生按当前用户过滤。
  - 教师不按当前用户过滤。
  - 最多返回 20 条。
- `toResponse()` 会进一步查询测试点详情，不适合直接复用为完整历史列表的转换方法。
- 实体 `SubmissionEntity.problemId` 是数据库题目主键。
- 对外 `SubmissionVO.problemId` 实际对应 `SubmissionEntity.problemKey`，是字符串题目编号。

**禁止混淆两种 `problemId`，也禁止先取教师全平台记录，再在浏览器中筛选本人。**

## 三、后端实现步骤与接口契约

### 步骤 1：新增专用查询 DTO 和轻量 VO

在 `pojo` 模块现有对应包下新增：

1. `MySubmissionQueryDTO`
2. `SubmissionSummaryVO`
3. `MySubmissionPageVO`

使用现有 Lombok 风格，例如 `@Data`，不手写成组 getter/setter。

#### 查询参数

新增接口：

```text
GET /api/submissions/mine
```

| 参数 | 类型 | 默认值 | 规则 |
|---|---|---|---|
| `page` | Integer | 1 | 必须 ≥ 1 |
| `pageSize` | Integer | 20 | 必须在 1～100 |
| `problemId` | String | 不筛选 | trim 后为空则不筛选，最长 64 字符；匹配 `problem_key` |
| `language` | String | 不筛选 | 非空时只能为 `JAVA21`、`CPP17` |
| `verdict` | String | 不筛选 | 非空时必须为现有 `Verdict` 枚举值 |

- 不提供 `userId` 参数。
- 空字符串的语言、结果参数按不筛选处理。
- 非法参数返回项目约定的参数错误，业务错误码为 400，不返回 500。
- 非数字页码的绑定异常也必须按现有全局异常机制正确处理。
- 查询条件之间使用 AND。

#### 返回结构

继续使用 `Result` 包装，`data` 固定为：

```ts
interface MySubmissionPage {
  items: SubmissionSummary[];
  page: number;
  pageSize: number;
  total: number;
  totalPages: number;
}

interface SubmissionSummary {
  submissionId: number;
  problemId: string;
  language: Language;
  status: SubmissionStatus;
  verdict: Verdict;
  createdAt: string;
}
```

约束：

- `problemId` 返回字符串 `problemKey`。
- 沿用项目现有时间序列化方式。
- 不返回源代码、编译输出、运行输出或测试点。
- 不返回用户信息，因为该接口固定属于当前用户。
- 没有数据时：`items=[]`、`total=0`、`totalPages=0`，`page` 保留请求值。
- 请求超过最后一页时返回空列表和真实总数，不报错，不在后端偷偷修改页码。

### 步骤 2：新增数据库分页查询

在现有 `SubmissionMapper` 中增加专用统计和分页查询方法，使用 MyBatis 参数绑定及动态 SQL，不引入分页插件。

查询条件固定包含：

```text
user_id = 当前登录用户ID
```

可选条件：

```text
problem_key = problemId
language = language
verdict = verdict
```

排序固定为：

```sql
ORDER BY created_at DESC, id DESC
```

分页使用绑定参数：

```sql
LIMIT #{pageSize} OFFSET #{offset}
```

实现要求：

- `offset = ((long) page - 1) * pageSize`，避免整数乘法溢出。
- count 查询和列表查询必须使用完全相同的过滤条件。
- 参数一律通过 `#{...}` 绑定，禁止 `${...}` 和用户输入拼接 SQL。
- 只选择摘要字段，不查询源码和运行输出。
- 使用显式结果映射，确保 `id → submissionId`、`problem_key → problemId`。
- 不调用 `submissionCaseMapper`。
- 不把所有历史记录加载到 Java 内存后分页。
- 无数据或请求页超过范围时，可以在 count 后直接返回空列表。

本次不修改数据库表结构、不新增索引；不能为本功能擅自执行数据库迁移。

### 步骤 3：接入 Service 和 Controller

在 `SubmissionService` 新增：

```java
MySubmissionPageVO listMine(MySubmissionQueryDTO query);
```

`SubmissionServiceImpl.listMine()` 按以下顺序执行：

1. 调用 `userService.requireCurrentUser()`。
2. 标准化并验证查询参数。
3. 使用当前用户 ID 查询符合条件的总数。
4. 查询当前页摘要数据。
5. 计算 `totalPages` 并返回分页 VO。

安全约束：

- 学生和教师走同一条当前用户过滤逻辑。
- 不得使用 `viewer.isTeacher()` 绕过该接口的用户过滤。
- 保留 `listRecent()` 原有语义。
- 保留现有详情权限以及隐藏测试点保护。

`SubmissionController` 新增 `/mine` 的 GET 映射，继续沿用类上的登录要求。

必须验证 `/api/submissions/mine` 被静态路由正确处理，而不是进入 `/{id}` 的数字参数转换。

**阶段完成条件：** 后端能够独立返回当前用户的分页摘要，不影响旧接口。

## 四、前端页面与迁移步骤

### 步骤 4：补充类型与 API 方法

在 `front-end/src/types.ts` 增加：

- `MySubmissionQuery`
- `SubmissionSummary`
- `MySubmissionPage`

复用现有 `Language`、`Verdict`、`SubmissionStatus` 类型。

在 `front-end/src/api/client.ts` 新增：

```ts
listMySubmissions(query: MySubmissionQuery): Promise<MySubmissionPage>
```

使用现有 `request` 和 `URLSearchParams`：

- 请求 `/api/submissions/mine`。
- 不发送空筛选项。
- 不提交用户 ID。
- 保留已有 `listSubmissions()`，本次不修改其契约。

### 步骤 5：创建独立页面

新增：

`front-end/src/pages/MySubmissionsPage.vue`

采用 `<script setup lang="ts">` 和现有 Vue Composition API。

#### 页面布局

```text
我的提交
查看你的历史代码提交与评测结果。

[题目编号____________] [语言：全部▼] [结果：全部▼]
[查询] [重置]                             [刷新]

共 N 条记录

提交编号 | 题目编号 | 语言 | 提交时间 | 状态 / 结果 | 操作
#123     | a-plus-b | C++17 | ...     | 通过        | 查看详情

每页 [20▼]          第 X / Y 页          [上一页] [下一页]
```

视觉规定：

- 页面根节点使用 `page-stack my-submissions-page`。
- 标题、筛选区、列表保持统一左对齐。
- 复用 `content-panel`、现有按钮及 `VerdictBadge`。
- 不新增大面积统计卡片、渐变背景或装饰图表。
- 使用语义化 `<table>`，明确列标题。
- 提交编号、题目编号使用现有等宽字体风格。
- 题目编号本次展示为文本；“查看详情”是进入详情的链接，不新增可能不适用于比赛题目的题目跳转。
- 不使用整行链接包裹其他链接。
- 桌面端完整显示表格；窄屏仅表格容器横向滚动，筛选控件换行，页面本身不能横向溢出。
- 新增样式放在组件的 `<style scoped>`，不改写全局提交列表样式。

#### 筛选、分页与地址栏

地址栏作为已应用条件的来源：

```text
/submissions?page=2&pageSize=20&problemId=a-plus-b&language=CPP17&verdict=ACCEPTED
```

交互固定如下：

1. 表单是草稿状态，输入不立即请求。
2. 点击“查询”或按 Enter，应用筛选并回到第一页。
3. 点击“重置”，清空筛选并恢复 `page=1&pageSize=20`。
4. 切换每页数量，保留筛选并回到第一页。
5. 翻页保留筛选和每页数量。
6. 点击“刷新”，按当前已应用条件重新请求，不应用尚未查询的草稿。
7. 浏览器前进、后退或刷新后，恢复地址栏对应条件。
8. 用户输入的无效地址栏参数使用默认值替换，并通过 `router.replace` 规范化；后端仍需独立校验。
9. 前端页容量仅接受 20、50、100，其余地址栏值恢复为 20。
10. 相同条件重复点击“查询”也必须能够重新请求。

使用单一查询入口，避免 `onMounted` 和立即执行的 watcher 重复加载。

#### 状态处理

- 首次加载：显示“正在加载提交记录…”。
- 加载失败：显示错误信息和“重试”，不能伪装成零条记录。
- 开始新的查询时清空旧表格，避免把旧筛选结果误当新结果。
- 请求中禁用查询、重置、刷新和翻页按钮。
- 使用递增请求序号，只有最后一次请求允许写入结果、错误和加载状态；卸载时使旧请求失效。
- 无筛选且总数为零：显示“还没有提交记录”，提供“去题库做题”链接。
- 有筛选且总数为零：显示“没有符合条件的提交”，提供重置操作。
- 总数大于零但请求页越界：替换为最后一页并重新请求。
- 总数为零而当前不是第一页：规范化回第一页，避免分页显示异常。
- 零条记录不显示“第 1 / 0 页”，隐藏页码导航即可。

#### 状态与结果展示

- `QUEUED`：排队中。
- `COMPILING`：编译中。
- `RUNNING`：运行中。
- `FINISHED`、`FAILED`：使用实际 `verdict` 的 `VerdictBadge`。
- `PENDING` 是评测结果值，不等同于某一个运行阶段；按结果筛选时直接匹配 `verdict`。
- 语言显示为 `C++17`、`Java 21`。
- 时间沿用中文本地化格式；无效时间显示 `—`。

### 步骤 6：接入导航与详情返回

修改路由：

```text
/submissions → MySubmissionsPage
/submissions/:id → 现有 SubmissionDetailPage
```

列表路由命名为 `my-submissions`，不添加 `public` 元信息，沿用登录守卫。

修改主导航：

```text
题库 | 我的提交 | 竞赛 | 管理后台（现有教师可见条件）
```

- “我的提交”对已登录用户显示，不区分学生、教师。
- 在 `/submissions` 和 `/submissions/:id` 高亮。
- 保留现有其他导航权限及高亮规则。

详情返回：

- 从列表进入详情时，携带 `returnTo=当前列表完整地址` 查询参数。
- 详情页增加“返回我的提交”，不替换原有题目入口。
- `returnTo` 仅接受解析后路径严格为 `/submissions` 的站内地址；其他值回退 `/submissions`。
- 不允许外链、协议相对地址或任意其他站内页面作为返回目标。
- 直接访问详情时，返回链接默认指向 `/submissions`。
- 不修改题目提交成功后的跳转，也不修改详情页轮询逻辑。

### 步骤 7：净化题库页面

在 `ProblemListPage.vue` 删除且仅删除提交相关内容：

- `listSubmissions` 导入和调用。
- `Submission` 类型导入。
- `submissions` 状态。
- 仅用于提交列表的 `VerdictBadge` 导入和 `formatDate()`。
- 顶部提交数量指标。
- 底部提交列表区块。

初始化改为保留标签加载和题目加载，不再使用包含提交请求的 `Promise.all`。

必须保留：

- 搜索、难度、知识点筛选。
- 收藏和已解决筛选。
- 收藏按钮及失败回滚。
- 题目列表、题目数量、支持语言指标。
- 原有加载、刷新、错误处理。

**阶段完成条件：** 打开题库页不再产生提交列表请求，也不存在教师/学生提交区域文案。

## 五、测试、验收与执行纪律

### 5.1 后端自动化测试

新增 `SubmissionServiceImplMySubmissionsTests`，参考现有 `SubmissionServiceImplPermissionTests` 的 JUnit、AssertJ、Mockito 风格。

至少覆盖：

- 学生只查询自己的 ID。
- 教师同样只查询自己的 ID。
- 未登录不能查询。
- 默认页码、页容量正确。
- 页码为零、负数以及页容量超出范围被拒绝。
- 非法语言、结果、过长题目编号被拒绝。
- 空字符串参数正确归一化。
- 组合筛选参数正确传给统计和分页查询。
- offset 使用 long 计算。
- 零记录、末页不足一页、越界页返回符合契约。
- `problemId` 使用 `problemKey` 而不是数值主键。
- 列表逻辑不访问测试点 Mapper。

增加接口和真实 Mapper 查询测试，不能仅靠 Mockito 宣称 SQL 正确：

- `/mine` 不被 `/{id}` 捕获。
- 非数字页码按参数错误处理。
- 同一提交时间下按 ID 降序，静态数据翻页无重复。
- 统计查询与列表查询过滤条件一致。
- 当前用户和其他用户混合数据下，不泄漏他人记录。
- 带引号的题目编号按普通绑定值查询，不改变 SQL 含义。
- 返回 JSON 不含源码、测试点及运行输出。

优先复用仓库现有数据库测试方式；如果没有可用测试数据库，不新增测试依赖，提供可在隔离测试库执行的验证步骤，并明确标记“未执行”，不得写成测试通过。

### 5.2 前端手工验收

| 场景 | 通过标准 |
|---|---|
| 打开题库 | 无提交列表、无提交数量、无提交列表网络请求 |
| 学生打开我的提交 | 只看到本人记录 |
| 教师打开我的提交 | 只看到本人记录，不是全平台记录 |
| 至少 25 条记录 | 默认第一页 20 条，其余可在第二页查看 |
| 组合筛选 | 题目编号、语言和结果同时生效 |
| 查询、重置、刷新 | 符合固定交互，不误用未提交草稿 |
| 地址栏恢复 | 刷新及浏览器前进后退能恢复条件 |
| 详情返回 | 保留原页码和筛选 |
| 直接访问详情 | 返回默认提交列表，不发生外部跳转 |
| 网络失败 | 显示错误及重试，不显示“没有提交” |
| 快速切换地址 | 旧响应不覆盖新结果 |
| 未登录访问 | 登录后按现有守卫返回目标地址 |
| 移动端 375px | 控件不重叠，仅表格容器可横向滚动 |
| 桌面端 1440px | 标题、筛选、列标题和数据对齐 |
| 回归检查 | 收藏、题目筛选、提交代码、详情轮询仍正常 |

分页测试使用静态记录集；新增提交可能自然改变 offset 分页边界，本次不实现历史快照。

### 5.3 验证命令

后端目录：

```powershell
cd E:\CodingStarOJ\back-end\CodingStarOJ
mvn test
```

前端目录：

```powershell
cd E:\CodingStarOJ\front-end
npm run build
```

人工检查：

```powershell
npm run dev
```

不得自动修改生成的 `node_modules`、`dist`、`target` 内容，不得为修复本功能顺便升级依赖。

### 5.4 给实现模型的执行规则

1. 按步骤 1～7 顺序实现，不先删除旧页面再猜测接口。
2. 开始前检查工作区已有修改，不覆盖用户工作。
3. 只修改本计划相关代码；不重构鉴权、比赛权限或判题执行。
4. 每完成后端或前端一个阶段，先运行对应验证，再继续。
5. 编译错误优先检查类型、导入和方法签名，不得通过 `any`、关闭类型检查或删除测试绕过。
6. 无法执行的测试必须说明原因，不得声称已通过。
7. 最终交付列出变更文件、接口契约、验证结果以及桌面/移动端页面截图。
8. 最终确认以下五项全部成立：
   - 题库不再请求或展示提交记录。
   - “我的提交”对所有角色均只返回本人数据。
   - 服务端分页能够访问超过原有 20 条上限的记录。
   - 筛选、翻页、详情返回、错误重试可用。
   - 原有提交创建、详情权限和隐藏测试点保护未改变。
