package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.Language;

@Getter
@Setter
public class SaveProblemSolutionDTO {
    private Language language;
    private String sourceCode;

}
