package com.example.pojo.vo;

import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 创建提交响应VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "创建提交响应")
public class CreateSubmissionVO {

    @Schema(description = "提交ID", example = "1")
    private Long submissionId;

    @Schema(description = "提交状态")
    private SubmissionStatus status;

    @Schema(description = "判题结果")
    private Verdict verdict;

    @Schema(description = "创建时间")
    private LocalDateTime createdAt;
}
