package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public class PromoteAiTestInputDTO {
    private List<String> candidateIds;
    private Boolean confirmReviewed;

}
