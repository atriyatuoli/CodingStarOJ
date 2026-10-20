package com.example.pojo.vo;

import com.example.pojo.enums.AiCandidateValidationStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * AI测试输入候选VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "AI生成的测试输入候选")
public class AiTestInputCandidateVO {

    @Schema(description = "候选ID", example = "cand_abc123")
    private String candidateId;

    @Schema(description = "测试类别", example = "BOUNDARY")
    private String category;

    @Schema(description = "输入数据")
    private String inputData;

    @Schema(description = "生成说明")
    private String explanation;

    @Schema(description = "覆盖的风险点列表")
    private List<String> coveredRisks;

    @Schema(description = "验证状态")
    private AiCandidateValidationStatus validationStatus;

    @Schema(description = "警告信息列表")
    private List<String> warnings;

    @Schema(description = "预期输出（验证后填充）")
    private String expectedOutput;

    @Schema(description = "验证详情")
    private String validationDetail;

    @Schema(description = "参考解决方案一致性", example = "ALL_AGREE")
    private String solutionAgreement;

    @Schema(description = "Oracle指纹")
    private String oracleFingerprint;

    @Schema(description = "区分度得分", example = "85")
    private Integer discriminationScore;

    @Schema(description = "是否已保存为草稿", example = "false")
    private Boolean saved;

    @Schema(description = "是否已提升为正式用例", example = "false")
    private Boolean promoted;

    @Schema(description = "提升后的用例索引", example = "3")
    private Integer promotedCaseIndex;

    @Schema(description = "审核者ID", example = "1")
    private Long reviewedBy;

    @Schema(description = "审核时间")
    private LocalDateTime reviewedAt;
}
