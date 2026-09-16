package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.Language;
import com.example.pojo.enums.ProblemDifficulty;

import java.util.List;

@Getter
@Setter
public class ProblemSummaryVO {
    private String id;
    private String title;
    private Long timeLimitMs;
    private Long memoryLimitMb;
    private List<Language> supportedLanguages;
    private Boolean referenceReady;
    private String publicationStatus;
    private ProblemDifficulty difficulty;
    private List<ProblemTagVO> tags;
    private Boolean personalStateAvailable;
    private Boolean favorite;
    private Boolean solved;

}


