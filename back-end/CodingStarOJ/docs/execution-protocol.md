# 执行请求关联与响应期限

核心通过共享 `SandboxExecutionService` 调用独立的 `oj-judge`，普通提交、标程、AI 候选输入验证、自动出题 validator 和区分度评分都复用同一客户端。源码、产物与输入只在受保护的请求体中传递；Docker 凭据留在执行服务，比较答案和计分仍由业务服务负责。

## v2 契约

私有接口为 `GET /internal/v2/health`、`POST /internal/v2/compilations`、`POST /internal/v2/runs`，要求 `X-Judge-Token` 和 `X-Judge-Protocol: execution-v2`。原有资源限制、请求字节限制、产物路径白名单、节点并发预算和可信监督器指标继续生效。

服务端为题目自测生成以 `selfrun-` 开头的任务 ID。JudgeServiceClient 在 v1、v2 的编译和运行 POST 中均据此设置 `X-Judge-Workload: self-run`。执行节点按教练负载相同的规则为普通任务保留最后一个槽位，容量不足时在解析请求体前返回协议头和 HTTP 429。客户端将对应协议的自测 429 识别为 `CAPACITY_EXHAUSTED`。

v2 自测遇到 Docker 确认的容器超时或内存强杀时，监督器可能来不及返回可信用量。此时执行节点以 `container-limit-v1` 标记宿主机给出的超时或 OOM 标志，用量字段设为 -1；自测客户端展示对应限制状态，公开接口中的用时和内存均为 null。缺少可信用量及宿主机终止证据时，自测返回系统错误。

两个 POST 的请求体都包含 `call`：

```json
{
  "attempt": {"taskId": "task-71", "round": 3, "attemptId": "12"},
  "executionId": "fedcad84-647f-49ea-ae48-c5dc069477e4"
}
```

提交的 `taskId` 对应持久任务 ID，`round` 对应固定评测轮次，`attemptId` 对应租约 fencing token。AI/标程验证没有提交评测轮次，`round` 为 `null`；候选输入验证用生成任务 ID 关联，同一批验证共享一个随机尝试 ID，自动出题 validator 使用生成任务的租约令牌。这些值不使用模型调用次数，也不包含源码、输入、答案、题面或凭据。

每次编译、每次运行各生成一个新的 UUID `executionId`。响应保留原有 `Result` 包装，`data` 为 `{"call": <原关联信息>, "result": <Compilation 或 RunResult>}`。客户端核对完整关联信息，拒绝旧轮次、错误尝试或其他调用的响应。关联用于诊断，不构成远端执行去重键；请求重放仍可能创建新的执行。

执行服务仅记录任务、轮次、尝试、调用 ID 和操作类型；容器名称使用调用 UUID。核心的安全错误日志包含相同关联信息，便于从提交故障或 AI 验证失败定位执行请求，不记录请求体和凭据。

## 总期限与未知状态

`JUDGE_SERVICE_TIMEOUT_MS` 默认 `180000`，限制每次 HTTP 操作。选定目标后、编码请求前开始计算预算；发送请求、等待响应头、读取完整响应体共享剩余预算。响应头已到达、响应体不再返回或缓慢返回，都不能重置这个期限。发现不到实例时直接失败，发现模式不回退固定地址。

超时、断连、调用线程中断、无效响应或无法核对关联时，不确认远端程序是否结束。客户端取消本地 HTTP future 只释放本地等待与连接资源；执行服务可能继续运行并按原有 Docker 资源期限回收。本客户端不自动重发 POST、不跟随重定向，也不自动尝试旧协议；部署时应保持 JDK 默认的非幂等请求重试策略，不启用 `jdk.httpclient.enableAllMethodRetry`。

`ExecutionRequestException` 提供安全的原因、`NOT_SENT`/`UNKNOWN` 状态与调用关联。发送后的失败统一保守报告 `UNKNOWN`，即使远端可能尚未开始。普通提交保留固定评测依据，并在已有持久重试预算内处理，状态接口 `/api/submissions/{id}/execution` 的 `failureCode` 为 `EXECUTION_STATE_UNKNOWN`；结果仍受轮次和尝试隔离。AI 验证返回失败摘要，不生成可审核的答案或通过结论。响应缺字段、指标不可信或编译产物为空均拒绝采信。

进程崩溃后的容器扫描和回收见[执行资源恢复说明](execution-resource-recovery.md)；本协议不承诺代码恰好执行一次，资源清理完成也不构成成功执行的证据。

## 兼容部署与回退

| 核心客户端 | 执行服务 | 行为 |
| --- | --- | --- |
| 旧 v1 客户端 | 新执行服务 | 继续使用 `/internal/v1/*`，原响应不变 |
| 新客户端默认 v2 | 新执行服务 | 校验关联的 v2 请求/响应 |
| 新客户端显式配置 v1 | 旧或新执行服务 | 迁移兼容，响应不具备 v2 关联校验 |
| 新客户端默认 v2 | 旧执行服务 | 明确失败，不自动降级重发 |

先升级执行服务，再升级核心。需回退时，在核心显式配置 `JUDGE_SERVICE_PROTOCOL=execution-v1` 后重启；升级完成恢复 `execution-v2`。执行服务同时支持两套路径，协议头必须与路径一致。共享接口的旧 owner 方法保留源码兼容，新客户端通过它们调用时也默认使用 v2；正式业务路径使用结构化尝试参数。

## 验证入口

`JudgeServiceClientTests` 使用真实 HTTP/TCP 桩验证上传阻塞、响应头缺失、响应体卡住、响应丢失、无重放、响应关联和完整指标。`ExecutionControllerTests` 验证双版本、令牌、关联校验、字节/资源限制；既有提交恢复与 AI 验证测试验证失败关闭。真实联调可启用 `JudgeServiceLiveTests` 和 `DockerJudgeLiveTests`，需通过私有环境提供执行令牌和 Docker 地址。
