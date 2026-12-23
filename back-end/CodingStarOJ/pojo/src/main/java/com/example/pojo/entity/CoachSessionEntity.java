package com.example.pojo.entity;

/** Session and its current prediction, scoped to a single candidate. */
public record CoachSessionEntity(
        String id, long userId, long submissionId, long problemId, String evaluationVersion, String consentDisclosure,
        String status, String message, String candidateId, String candidateInput, String actualOutput,
        String expectedOutput, boolean verified, String prediction, boolean runRequested
) {}
