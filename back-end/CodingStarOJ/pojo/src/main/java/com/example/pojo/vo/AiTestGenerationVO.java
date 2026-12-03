package com.example.pojo.vo;

import com.example.pojo.enums.AiGenerationStatus;
import com.example.pojo.enums.AiCandidateValidationStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * AI测试用例生成VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "AI测试用例生成信息")
public class AiTestGenerationVO {

    @Schema(description = "生成ID", example = "gen_abc123")
    private String generationId;
    private AiTaskExecutionVO execution;

    @Schema(description = "题目ID", example = "two-sum")
    private String problemId;

    @Schema(description = "生成状态")
    private AiGenerationStatus status;

    @Schema(description = "请求生成数量", example = "10")
    private Integer requestedCount;

    @Schema(description = "实际生成数量", example = "10")
    private Integer generatedCount;

    @Schema(description = "验证通过数量", example = "8")
    private Integer validCount;

    @Schema(description = "当前阶段", example = "VALIDATING")
    private String stage;

    @Schema(description = "输入规范描述")
    private String inputSpec;

    @Schema(description = "候选测试输入列表")
    private List<AiTestInputCandidateVO> candidates;

    @Schema(description = "警告信息列表")
    private List<String> warnings;

    @Schema(description = "本次生成引用的知识资料及检索状态")
    private KnowledgeRetrievalVO knowledgeRetrieval;

    @Schema(description = "错误消息")
    private String errorMessage;

    @Schema(description = "创建时间")
    private LocalDateTime createdAt;

    @Schema(description = "完成时间")
    private LocalDateTime finishedAt;
}
