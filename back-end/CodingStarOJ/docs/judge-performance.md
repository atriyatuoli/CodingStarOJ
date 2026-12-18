# 判题耗时与隔离方案

## 2026-12-13 虚拟机实测

通过 `DockerJudgeLiveTests.compareColdAndWarmHello` 直接调用执行服务。C++17 使用 iostream 输出 Hello，时限 1 秒，内存 256 MiB。每组新建服务实例，编译一次，同一产物在三个独立容器中运行。冷启动指该实例没有校准缓存。耗时包含 Docker 远程调用与容器清理，不含业务排队、HTTP 网关和浏览器轮询。每组仅测一次，不代表并发吞吐或尾延迟。

| 监督器与设置 | 编译 ms | 首次运行 ms | 首次合计 ms | 后两次运行 ms |
| --- | ---: | ---: | ---: | ---: |
| 原镜像，校准开启 | 3266 | 6922 | 10188 | 1428 / 1390 |
| 原镜像，校准关闭 | 2859 | 1398 | 4257 | 1201 / 1413 |
| 新监督器，校准开启 | 2859 | 7247 | 10106 | 1306 / 1295 |
| 新监督器，校准关闭 | 3380 | 1485 | 4865 | 1566 / 1471 |

主要收益来自省去空程序编译和三次空跑。SIGCHLD 等待消除了固定 10 ms 轮询粒度，未观察到后续用例端到端加速。新监督器关闭校准时首次用例 CPU 8653 µs、峰值 RSS 1508 KiB、墙钟 11328 µs。另一次 Java Hello 兼容模式实测 CPU 316340 µs、RSS 27068 KiB，扣除基线后两者均为零。默认计量与切换风险见[执行协议](execution-protocol.md)。

Java A+B 的编译与下一次运行创建容器的日志间隔从约 8.22 秒降至 5.57 秒。仅给 javac 指定一个处理器、串行 GC 和一级分层编译，提交程序的 JVM 参数保持不变。此间隔含少量控制面开销。

复测时在已配置测试节点、镜像和独立资源范围的环境中设置 `CODINGSTAR_LIVE_DOCKER_TEST=true`。在 back-end/CodingStarOJ 运行以下命令并查看 HELLO 行。

```powershell
mvn -pl judge-service -am "-Dtest=DockerJudgeLiveTests#compareColdAndWarmHello" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

## 进一步降低多用例耗时

| 参考实现 | 可借鉴的机制 |
| --- | --- |
| [DOMjudge 判题节点](https://www.domjudge.org/docs/manual/main/install-judgehost.html) | 使用 cgroups 隔离和计量，控制判题进程分配与宿主负载，减少抖动。 |
| [Hydro 沙箱适配器](https://github.com/hydro-dev/Hydro/blob/master/packages/hydrojudge/src/sandbox.ts) | 独立设置 CPU、墙钟和内存限制，支持缓存输出文件，减少跨服务传输。 |
| [QDUOJ Judger](https://github.com/QingdaoU/Judger) | 使用 seccomp 限制系统调用。不同编译器和运行时需分别验证兼容性。 |
| [HUSTOJ 判题流程](https://github.com/zhblue/hustoj/blob/master/docs/Compostition-Code.md) | 文档展示父进程用 wait4 收集资源使用量，结合 ptrace 监控子进程。 |

## 同一次提交复用 Docker 运行容器

在同一虚拟机用 `case-reuse-v1` 增量镜像实测。每种语言编译一次，按顺序回显不同输入和容器主机名。每行均确认主机名相同，输入逐点变化。时间包含执行端 Docker 调用，排除编译、业务排队、客户端 HTTP 和最后的空闲回收。单轮数据不能代表并发吞吐或尾延迟。

| 语言 | 首点 ms | 第二点 ms | 第三点 ms |
| --- | ---: | ---: | ---: |
| C17 | 1056 | 293 | 第三点测试残留文件，含销毁 599 |
| C++17 | 1008 | 327 | 276 |
| Java21 | 1605 | 710 | 599 |
| Python3 | 1075 | 373 | 378 |

C17 额外检查在 `/tmp` 创建文件、留下独立进程组的子进程、更换执行尝试三种情况。后续用例均使用不同容器，临时文件不可见。每个测试点仍然重新启动用户程序。跨节点调度可能降低命中率，详见[执行协议](execution-protocol.md)。

配置测试 Docker 节点和独立资源范围后，在 back-end/CodingStarOJ 运行以下命令。

```powershell
$env:CODINGSTAR_LIVE_DOCKER_TEST = "true"
$env:CODINGSTAR_LIVE_REUSE_TEST = "true"
$env:JUDGE_DOCKER_IMAGE = "codingstaroj/judge-runner:case-reuse-v1"
mvn -pl judge-service -am "-Dtest=DockerCaseReuseTests,DockerJudgeLiveTests#reusesOnlyCleanCasesOfTheSameAttempt+reusesCompiledProgramsAcrossLanguages" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

## 后续可选原型

现有方案保留单独的编译容器、禁网、非特权执行、进程与输出上限，以及按资源归属回收。首次用例仍需创建和启动容器。若需继续降低首次耗时，可对比以下两种原型。

1. 预先启动少量空白一次性容器。按镜像和资源规格领取，执行后销毁，禁止将运行过用户代码的容器放回池中。需要处理空闲资源预算、所有权移交、期限和宕机回收。
2. 常驻 Linux 执行服务，每次创建独立命名空间、文件系统和 cgroup，编译产物在同一任务内只读复用。按用例统计进程组 CPU 和内存峰值。需要重新验证多进程计量、残留清理、语言兼容、故障恢复与执行协议。

两种原型都需对照单用例与多用例的首轮和稳态 p50、p95，并检查并发下的判定一致性、跨用例文件不可见性及超限后的资源回收。本次未引入这两项架构变动。
