package com.example.pojo.vo;

import java.time.LocalDateTime;

public record ProblemEvaluationVO(String evaluationVersion, LocalDateTime createdAt, ProblemEvaluationDataVO data) { }
