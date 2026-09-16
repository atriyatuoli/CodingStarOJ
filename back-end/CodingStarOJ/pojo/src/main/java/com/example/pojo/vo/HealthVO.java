package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.Language;

import java.util.List;

@Getter
@Setter
public class HealthVO {
    private String status;
    private String remoteHost;
    private String remoteBaseDir;
    private String executionMode;
    private String dockerImage;
    private String workspaceRoot;
    private Integer maxConcurrentJobs;
    private List<Language> supportedLanguages;

    public HealthVO() {
    }

    /** Status-only view for callers that are not allowed to see where the judge machine lives. */
    public HealthVO(String status) {
        this.status = status;
    }

    public HealthVO(String status, String remoteHost, String remoteBaseDir, Integer maxConcurrentJobs, List<Language> supportedLanguages) {
        this(status, remoteHost, remoteBaseDir, null, null, null, maxConcurrentJobs, supportedLanguages);
    }

    public HealthVO(String status, String remoteHost, String remoteBaseDir, String executionMode, String dockerImage, String workspaceRoot, Integer maxConcurrentJobs, List<Language> supportedLanguages) {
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
