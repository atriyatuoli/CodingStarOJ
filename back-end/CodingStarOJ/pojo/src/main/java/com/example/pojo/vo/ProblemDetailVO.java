package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.ProblemStatementFormat;

import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
public class ProblemDetailVO extends ProblemSummaryVO {
    private ProblemStatementFormat statementFormat;
    private String statementContent;
    private String description;
    private String inputDescription;
    private String outputDescription;
    private String sampleInput;
    private String sampleOutput;
    private String constraints;
    private Boolean archived;
    private List<ProblemSampleVO> samples = new ArrayList<>();

    public void setSamples(List<ProblemSampleVO> samples) { this.samples = samples == null ? new ArrayList<>() : samples; }
}
