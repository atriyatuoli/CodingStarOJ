package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

/** Safe, user-facing status for the teacher-only AI usability check. */
@Getter
@Setter
public class AiProblemGenerationHealthVO {
    private String status;
    private String message;

    public AiProblemGenerationHealthVO() {
    }

    public AiProblemGenerationHealthVO(String status, String message) {
        this.status = status;
        this.message = message;
    }

}
