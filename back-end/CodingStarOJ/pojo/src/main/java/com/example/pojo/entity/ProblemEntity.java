package com.example.pojo.entity;

import lombok.Getter;
import lombok.Setter;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("oj_problem")
@Getter
@Setter
public class ProblemEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String problemKey;
    private String difficulty;
    private String statementFormat;
    private String statementContent;
    private String title;
    private String description;
    private String inputDescription;
    private String outputDescription;
    private String sampleInput;
    private String sampleOutput;
    private String constraintsText;
    private Long timeLimitMs;
    private Long memoryLimitMb;
    private String supportedLanguages;
    private Boolean archived;
    private String publicationStatus;
    private Integer nextCaseIndex;
    private Long evaluationChangeSequence;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

}



