package com.example.pojo.vo;

public record CoachSessionVO(
        String id, long submissionId, String status, String message, String candidateId, String candidateInput,
        String actualOutput, String expectedOutput, boolean verified, String prediction, boolean runRequested
) {}
