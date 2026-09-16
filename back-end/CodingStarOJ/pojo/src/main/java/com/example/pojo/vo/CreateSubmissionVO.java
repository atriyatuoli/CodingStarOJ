package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;

import java.time.LocalDateTime;

@Getter
@Setter
public class CreateSubmissionVO {
    private Long submissionId;
    private SubmissionStatus status;
    private Verdict verdict;
    private LocalDateTime createdAt;

    public CreateSubmissionVO() {
    }

    public CreateSubmissionVO(Long submissionId, SubmissionStatus status, Verdict verdict, LocalDateTime createdAt) {
        this.submissionId = submissionId;
        this.status = status;
        this.verdict = verdict;
        this.createdAt = createdAt;
    }

}
