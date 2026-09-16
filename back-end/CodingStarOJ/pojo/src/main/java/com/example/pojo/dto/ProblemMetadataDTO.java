package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public class ProblemMetadataDTO {
    private String difficulty;
    private List<String> tagCodes;

}
