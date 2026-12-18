package com.example.common.properties;

import cn.hutool.core.text.StrSplitter;
import cn.hutool.core.util.StrUtil;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 判题系统配置属性
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Component
@ConfigurationProperties(prefix = "judge")
public class JudgeProperties {
    /**
     * 源代码最大字节数
     */
    private int maxSourceBytes = 65536;

    /**
     * 输出最大字节数
     */
    private int maxOutputBytes = 1048576;

    /**
     * 最大并发判题任务数
     */
    private int maxConcurrentJobs = 2;

    /**
     * 最大队列任务数
     */
    private int maxQueuedJobs = 100;

    /**
     * 每个用户最大待判提交数
     */
    private int maxPendingSubmissionsPerUser = 3;

    /**
     * 编译超时时间（毫秒）
     */
    private long compileTimeoutMs = 30000;

    /**
     * 运行超时时间（毫秒）
     */
    private long runTimeoutMs = 3000;

    /**
     * 队列超时时间（毫秒）
     * 防止任务长时间处于"待判"状态
     */
    private long queuedTimeoutMs = 300000;

    /**
     * CORS允许的源地址
     */
    private String corsAllowedOrigin = "http://localhost:5173";

    /**
     * 指标配置
     */
    private Metrics metrics = new Metrics();

    /**
     * Docker配置
     */
    private Docker docker = new Docker();

    /**
     * 获取CORS允许的源地址数组
     * 使用Hutool工具类简化字符串处理
     *
     * @return 源地址数组
     */
    public String[] getCorsAllowedOrigins() {
        if (StrUtil.isBlank(corsAllowedOrigin)) {
            return new String[0];
        }
        return StrSplitter.split(corsAllowedOrigin, ',', true, true)
                .stream()
                .distinct()
                .toArray(String[]::new);
    }

    /**
     * 性能指标配置
     * 控制原始沙箱使用与向用户显示的资源使用之间的差异
     */
    @Data
    public static class Metrics {
        /**
         * 是否启用指标标准化
         */
        private boolean normalizationEnabled = false;

        /**
         * 校准运行次数
         */
        private int calibrationRuns = 3;

        /**
         * 校准超时时间（毫秒）
         */
        private long calibrationTimeoutMs = 3000;

        /**
         * 墙上时间倍数
         */
        private double wallTimeMultiplier = 1.25;

        /**
         * 墙上时间宽限期（毫秒）
         */
        private long wallTimeGraceMs = 100;

        /**
         * 内存安全边界（MB）
         */
        private long memorySafetyMarginMb = 16;

        /**
         * 版本标识
         */
        private String version = "runtime-baseline-v1";
    }

    /**
     * Docker配置
     */
    @Data
    public static class Docker {
        /**
         * Docker主机地址
         */
        private String host = "";

        /**
         * Docker镜像名称
         */
        private String image = "codingstaroj/judge-runner:case-reuse-v1";

        private boolean reuseCases = true;

        /**
         * 连接超时时间（毫秒）
         */
        private long connectTimeoutMs = 5000;

        /**
         * 命令超时时间（毫秒）
         */
        private long commandTimeoutMs = 30000;

        /**
         * 超时宽限期（毫秒）
         */
        private long timeoutGraceMs = 2000;

        /** Stable deployment ownership on this Docker Engine; keep across service restarts. */
        private String resourceScope = "codingstaroj-default";

        /** Extra lifetime after the complete bounded Docker operation budget. */
        private long cleanupGraceMs = 30000;

        /** Period between durable Engine reconciliation scans. */
        private long recoveryIntervalMs = 10000;

        /**
         * 是否允许不安全连接
         */
        private boolean allowInsecure;

        /**
         * 最大进程数
         */
        private int maxProcesses = 64;

        /**
         * CPU核心数
         */
        private double cpus = 1.0;

        /**
         * 编译内存限制（MB）
         */
        private long compileMemoryMb = 1024;

        /**
         * 原生运行时开销（MB）
         */
        private long nativeRuntimeOverheadMb = 32;

        /** Container headroom for the Python interpreter and supervisor. */
        private long pythonRuntimeOverheadMb = 32;

        /**
         * Java运行时开销（MB）
         */
        private long javaRuntimeOverheadMb = 128;

        /**
         * 工作区tmpfs大小（MB）
         */
        private int workspaceTmpfsMb = 256;

        /** Per-container writable layer quota in MiB; null inherits the Docker daemon setting. */
        private Integer writableLayerMb;

        /**
         * 最大构建产物大小（字节）
         */
        private int maxArtifactBytes = 64 * 1024 * 1024;

        /**
         * Java Home路径
         */
        private String javaHome = "/opt/java/openjdk";
    }
}
