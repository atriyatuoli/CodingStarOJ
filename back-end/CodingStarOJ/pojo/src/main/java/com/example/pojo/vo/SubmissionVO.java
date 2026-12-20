package com.example.pojo.vo;

import com.example.pojo.enums.Language;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 提交记录VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "提交记录信息")
public class SubmissionVO {

    @Schema(description = "提交ID", example = "1")
    private Long submissionId;

    @Schema(description = "用户ID", example = "1")
    private Long userId;

    @Schema(description = "题目ID", example = "two-sum")
    private String problemId;

    @Schema(description = "编程语言")
    private Language language;

    @Schema(description = "提交状态")
    private SubmissionStatus status;

    @Schema(description = "判题结果")
    private Verdict verdict;

    @Schema(description = "固定评测版本；历史依据未留存时为 null")
    private String evaluationVersion;

    @Schema(description = "评测轮次，首次为 0")
    private Long evaluationRound;

    @Schema(description = "评测依据：FIXED 或 LEGACY")
    private String evaluationBasis;

    @Schema(description = "本轮固定计分规则；未记录时为 null")
    private String scoringPolicy;

    @Schema(description = "编译输出")
    private String compileOutput;

    @Schema(description = "运行时消息")
    private String runtimeMessage;

    @Schema(description = "创建时间")
    private LocalDateTime createdAt;

    @Schema(description = "开始时间")
    private LocalDateTime startedAt;

    @Schema(description = "完成时间")
    private LocalDateTime finishedAt;

    @Schema(description = "已记录结果的测试点数")
    private int evaluatedCaseCount;

    @Schema(description = "通过的测试点数")
    private long passedCaseCount;

    @Schema(description = "测试点详情，仅教师可见，学生返回空列表")
    private List<CaseResultVO> cases = new ArrayList<>();
}
