package com.example.pojo.vo;

import com.example.pojo.enums.Language;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 健康检查VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@NoArgsConstructor
@Schema(description = "系统健康状态信息")
public class HealthVO {

    @Schema(description = "系统状态", example = "UP")
    private String status;

    @Schema(description = "远程主机地址")
    private String remoteHost;

    @Schema(description = "远程基础目录")
    private String remoteBaseDir;

    @Schema(description = "执行模式")
    private String executionMode;

    @Schema(description = "Docker镜像")
    private String dockerImage;

    @Schema(description = "工作区根路径")
    private String workspaceRoot;

    @Schema(description = "最大并发任务数")
    private Integer maxConcurrentJobs;

    @Schema(description = "支持的编程语言")
    private List<Language> supportedLanguages;

    /**
     * 仅状态视图（用于未授权的调用者）
     */
    public HealthVO(String status) {
        this.status = status;
    }

    /**
     * 完整视图构造器
     */
    public HealthVO(String status, String remoteHost, String remoteBaseDir, Integer maxConcurrentJobs, List<Language> supportedLanguages) {
        this(status, remoteHost, remoteBaseDir, null, null, null, maxConcurrentJobs, supportedLanguages);
    }

    /**
     * 详细视图构造器
     */
    public HealthVO(String status, String remoteHost, String remoteBaseDir, String executionMode,
                    String dockerImage, String workspaceRoot, Integer maxConcurrentJobs,
                    List<Language> supportedLanguages) {
        this.status = status;
        this.remoteHost = remoteHost;
        this.remoteBaseDir = remoteBaseDir;
        this.executionMode = executionMode;
        this.dockerImage = dockerImage;
        this.workspaceRoot = workspaceRoot;
        this.maxConcurrentJobs = maxConcurrentJobs;
        this.supportedLanguages = supportedLanguages;
    }
}
