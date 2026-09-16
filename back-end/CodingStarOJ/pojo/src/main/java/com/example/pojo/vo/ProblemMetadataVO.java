package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.ProblemDifficulty;

import java.util.List;

@Getter
@Setter
public class ProblemMetadataVO {
    private ProblemDifficulty difficulty;
    private List<ProblemTagVO> tags;

}
