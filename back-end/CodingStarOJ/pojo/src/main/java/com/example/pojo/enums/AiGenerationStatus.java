package com.example.pojo.enums;

public enum AiGenerationStatus {
    QUEUED,
    GENERATING,
    VALIDATING,
    EXECUTING,
    SUCCEEDED,
    PARTIAL_SUCCESS,
    UNCERTAIN,
    FAILED,
    CANCELLED
}
