package com.example.common.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * AI生成配置属性
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Component
@ConfigurationProperties(prefix = "ai-generation")
public class AiGenerationProperties {
    /**
     * AI Agent服务基础URL
     */
    private String agentBaseUrl = "http://127.0.0.1:8001";

    /** Use discovery exclusively when enabled; the URL is only for explicit direct mode. */
    private boolean agentDiscoveryEnabled;
    private String agentServiceId = "oj-agent";

    /**
     * AI Agent认证令牌（不应在代码中提供默认值，必须从环境变量配置）
     */
    private String agentToken = "";

    /**
     * 健康检查超时时间（秒）
     * 健康检查端点会执行真实的Provider探测
     */
    private int healthTimeoutSeconds = 45;

    /**
     * 生成任务超时时间（秒）
     */
    private int timeoutSeconds = 750;

    /**
     * 数据库工作者租约最大持续时间（秒）
     * 必须大于Agent超时时间
     */
    private int leaseSeconds = 1200;

    /**
     * 最大并发任务数
     */
    private int maxConcurrentJobs = 1;

    /**
     * 最大队列任务数
     */
    private int maxQueuedJobs = 20;

    /**
     * 每个用户最大待处理任务数
     */
    private int maxPendingJobsPerUser = 2;

    /**
     * 最大测试用例数量
     */
    private int maxCaseCount = 20;

    /**
     * 输入数据最大字节数
     */
    private int maxInputBytes = 65536;

    /**
     * 响应数据最大字节数
     */
    private int maxResponseBytes = 1048576;

    /**
     * 附加需求最大长度
     */
    private int maxAdditionalRequirementsLength = 1000;

    /**
     * 是否启用评分功能
     */
    private boolean scoringEnabled;

    /**
     * 历史WA（Wrong Answer）记录数量限制
     */
    private int historyWaLimit = 10;
}
