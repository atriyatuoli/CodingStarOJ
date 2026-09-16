package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.Language;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
public class SubmissionVO {
    private Long submissionId;
    private Long userId;
    private String problemId;
    private Language language;
    private SubmissionStatus status;
    private Verdict verdict;
    private String compileOutput;
    private String runtimeMessage;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private List<CaseResultVO> cases = new ArrayList<>();

}
