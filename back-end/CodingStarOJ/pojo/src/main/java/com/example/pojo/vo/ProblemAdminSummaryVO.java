package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
public class ProblemAdminSummaryVO extends ProblemSummaryVO {
    private Long domainId;
    private Boolean archived;
    private Boolean hiddenByContest;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

}
