package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.Language;

@Getter
@Setter
public class CreateSubmissionDTO {
    private String problemId;
    private Language language;
    private String sourceCode;
    /**
     * Contest the submission belongs to. Null means the submission came from the public
     * problem library. The attribution is decided here and never re-derived later, so a
     * submission keeps its contest even if the contest window changes.
     */
    private Long contestId;
}