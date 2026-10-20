package com.example.pojo.vo;

import com.example.pojo.enums.CaseStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 测试用例结果VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "测试用例执行结果")
public class CaseResultVO {

    @Schema(description = "用例序号", example = "1")
    private Integer index;

    @Schema(description = "执行状态")
    private CaseStatus status;

    @Schema(description = "执行时间(毫秒，基准调整后)", example = "123")
    private Long timeMs;

    @Schema(description = "执行时间(微秒，基准调整后)", example = "123456")
    private Long timeUs;

    @Schema(description = "内存使用(KB，基准调整后)", example = "2048")
    private Long memoryKb;

    @Schema(description = "CPU时间(微秒，教师可见)", example = "125000")
    private Long cpuTimeUs;

    @Schema(description = "墙钟时间(微秒，教师可见)", example = "130000")
    private Long wallTimeUs;

    @Schema(description = "原始内存使用(KB，教师可见)", example = "2560")
    private Long rawMemoryKb;

    @Schema(description = "内存基准值(KB，教师可见)", example = "512")
    private Long memoryBaselineKb;

    @Schema(description = "指标版本", example = "runtime-baseline-v1")
    private String metricsVersion;

    @Schema(description = "执行消息")
    private String message;

    @Schema(description = "期望输出")
    private String expectedOutput;

    @Schema(description = "实际输出")
    private String actualOutput;

    @Schema(description = "是否为示例用例", example = "false")
    private boolean sample;

    @Schema(description = "输出是否对当前查看者隐藏", example = "false")
    private boolean outputHidden;
}
