package com.example.pojo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("oj_problem_evaluation")
public class ProblemEvaluationEntity {
    @TableId(type = IdType.INPUT)
    private String evaluationVersion;
    private Long problemId;
    private String dataJson;
    private LocalDateTime createdAt;
}
