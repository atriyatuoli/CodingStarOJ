# 执行请求关联与响应期限

## 判题引擎选择

`judge-service` 默认使用 `JUDGE_ENGINE=docker`。可选的 `go-judge` 实现复用内部 v1、v2 编译和运行接口、关联字段、鉴权及并发准入。提交服务仍按测试点调用并比较答案。Docker 专属的资源诊断接口、健康检查和定时回收任务仅在 Docker 模式启用。

### 独立验证

1. 准备独立 Linux 执行节点，使用 cgroup 的 CPU、内存、PID 控制器和 go-judge 的 `-no-fallback`。准备 `codingstaroj/judge-runner:python3-v1` 和 `criyle/go-judge:v1.14.2` 两个镜像，在后端根目录用 PowerShell 执行 `Get-Content judge-service/Dockerfile.go-judge | docker build -t codingstaroj/go-judge:compat-v1 -`。镜像将 JDK 只读挂载进沙箱。
2. 将执行器放在专用隔离环境。镜像默认仅监听自身网络命名空间的 `127.0.0.1:5050`。本机连接要求两个服务共享网络命名空间或使用安全隧道。远程连接使用带鉴权的 HTTPS 反向代理，限制来源，禁止直接暴露执行和文件接口。配置服务端文件过期时间，建议至少 10 分钟，回收中断请求留下的文件。
3. 单独启动测试用 judge-service，关闭服务发现，使用空闲端口及独立的 `JUDGE_SERVICE_TOKEN`。设置 `JUDGE_ENGINE=go-judge`、`GO_JUDGE_ENDPOINT=http://127.0.0.1:5050`，启用后端鉴权时通过 `GO_JUDGE_TOKEN` 传递独立的 Bearer 令牌。远程地址必须提供令牌。JDK 默认在 `/opt/java/openjdk`，使用其他路径时同步修改挂载和 `GO_JUDGE_JAVA_HOME`。关闭 Docker 专用的基线校准。
4. 检查 `/actuator/health/readiness` 以及鉴权后的 `/internal/v2/health`。探针检查执行资源、后端鉴权和四语言工具链。普通 `/health` 只说明进程存活。设置 `CODINGSTAR_LIVE_GO_JUDGE_TEST=true` 后运行 `mvn -pl judge-service -am "-Dtest=GoJudgeLiveTests" "-Dsurefire.failIfNoSpecifiedTests=false" test`，验证真实后端。日常回归不需要运行中的 go-judge。

### 切换和回退

先暂停新任务派发，等待正式判题、自测、标程和生成任务退出。在所有执行节点统一设置 `JUDGE_ENGINE=go-judge` 并重启，确认就绪后恢复派发。回退时同样排空后改回 `docker`。业务服务仍指向 judge-service，不能将 `JUDGE_SERVICE_BASE_URL` 直接指向 go-judge。

两种引擎的产物格式不同，禁止同一尝试混用。go-judge 使用原生二进制、JAR 或 Python 源文件，通过协议的字节字段跨节点传递。仅带轮次的同一任务、尝试、语言和产物摘要允许复用本节点 fileId，空闲 30 秒后定期清理。执行节点故障返回服务错误，不在同一请求内改用 Docker 重跑。计量版本为 `go-judge-cgroup-v1`，统计 CPU 时间、墙钟时间和 cgroup 内存，与 Docker 的峰值 RSS 存在差异。历史结果保持原计量版本，切换前验证低限额题和重测策略。下文的 Docker 复用及校准规则只适用于旧引擎。

执行服务按 UTF-8 接收最多 128 KiB 源码和 16 MiB 输入。普通运行输出上限 8 MiB。题库通过内部 v2 协议以 problem-generator- 前缀关联生成器，运行输出最多 16 MiB，每次限时 3000 ms，内存 256 MiB。自测入口另限输入 1 MiB。大请求部署需按并发验证 JVM 堆和代理请求体预算。

核心通过共享 `SandboxExecutionService` 调用独立的 `oj-judge`，普通提交、标程、AI 候选输入验证、自动出题 validator 和区分度评分都复用同一客户端。源码、产物与输入只在受保护的请求体中传递；Docker 凭据留在执行服务，比较答案和计分仍由业务服务负责。

## 运行计量与迁移

默认使用 `rusage-v2`。每个用例启动独立进程。监督器通过 `wait4` 取用户态与内核态 CPU 时间之和（微秒）和峰值常驻内存（KiB）。`timeUs=cpuTimeUs`，`timeMs` 向上取整，`memoryKb=rawMemoryKb`，`memoryBaselineKb=0`。这些数值包含语言运行时启动。RSS 不等于整个进程树的同时驻留总量，Docker 内存及进程数上限继续独立生效。

同一节点上的 v2 运行仅在任务、非空轮次、尝试、镜像 ID、产物 SHA-256、运行命令和内存上限均匹配时复用。客户端仍逐点提交产物和输入，命中时 Docker 只接收新的输入。每次使用新的监督器、标准流和用户进程。编译、v1、无轮次任务和未声明 `codingstaroj.case-reuse=1` 的旧镜像均使用一次性容器。通过 `JUDGE_DOCKER_REUSE_CASES=false` 关闭复用。

监督器启用子进程托管，检查后代、可写目录、共享内存和消息队列。监督器退出码 200 表示本点结果仍由结果帧决定，但必须删除容器。仅正常退出、无 OOM、容器仍在运行且检查通过时才可再次使用。禁用 JVM 性能计数文件以避免临时目录残留。复用时测试点共享容器命名空间和内核缓存，若要求每点独立命名空间请关闭复用。空闲期限与回收见[执行资源恢复说明](execution-resource-recovery.md)。

CPU 与 RSS 按题目对该语言的实际限额判定。容器额外内存仅用于运行环境。墙钟另设上限，默认取时限的 1.25 倍和时限加 100 ms 中较大者。新版监督器从 fork 前计至回收子进程，等待 SIGCHLD 或期限到达，不计回传输出、Docker 生命周期、编译与队列等待。

升级时重建 runner 镜像并通过 `JUDGE_DOCKER_IMAGE` 指定新标签，更新 judge-service。先排空任务，所有节点统一口径再恢复派发。旧结果按原版本展示，无自动重测。新执行（含重测、标程验证、自测）使用当前节点配置。Java 和 Python 启动成本可能使低限额题目的裁决变化，切换前应回放标程及边界提交。比赛期间需要沿用旧规则时，全部节点设置 `JUDGE_METRICS_NORMALIZATION_ENABLED=true` 并沿用原镜像。完整回退需恢复旧服务和镜像。

## C17 编译与运行

v1 与 v2 均接受 `C17`。执行节点把源码写入 `/work/main.c`，使用 `gcc -std=c17 -O2 -pipe -o /work/main /work/main.c -lm` 编译。与 C++17 一样，编译返回可执行文件的归档，运行请求的 `artifactUploadPath` 必须为 `/work`。Java 21 使用 `/` 上传类文件归档。一次编译的产物可以用于多次独立运行。

C17 按题目的时间与内存限制执行。仅兼容模式使用同一镜像、相同内存配置的 C17 空程序校准指标，版本为 `runtime-baseline-v1-c17`。

## Python 3 语法检查与运行

v1、v2 的编译请求均接受语言值 `PYTHON3`。节点将源码写入 `/work/main.py`，执行 `/usr/bin/python3 -I -m py_compile /work/main.py`。语法错误返回编译失败及诊断。检查通过后，编译响应返回包含 `main.py` 的归档。运行请求保留产物语言和 `artifactUploadPath=/work`，每个用例启动新解释器执行 `/usr/bin/python3 -I -B /work/main.py`。

运行请求的 `timeLimitMs` 与 `memoryLimitMb` 均为该语言的实际限额。题库在生成固定快照或计算当前执行限制时，将 Python 的两项基础值各乘 2 一次。执行节点直接使用收到的值。两个协议版本接受的 Python 上限为 120000 ms、4096 MiB，其余语言为 60000 ms、2048 MiB。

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
