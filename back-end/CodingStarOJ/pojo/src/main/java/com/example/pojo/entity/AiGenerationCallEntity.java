package com.example.pojo.entity;

import lombok.Getter;
import lombok.Setter;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("oj_ai_generation_call")
@Getter
@Setter
public class AiGenerationCallEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String generationId;
    private String stage;
    private String prompt;
    private String rawResponse;
    private Integer promptTokens;
    private Integer completionTokens;
    private Long durationMs;
    private LocalDateTime createdAt;

}
