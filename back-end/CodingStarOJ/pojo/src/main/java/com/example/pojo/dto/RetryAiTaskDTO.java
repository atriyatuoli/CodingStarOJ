package com.example.pojo.dto;

import lombok.Data;

@Data
public class RetryAiTaskDTO {
    private Boolean confirmPossibleCharge;
    private String reason;
}
