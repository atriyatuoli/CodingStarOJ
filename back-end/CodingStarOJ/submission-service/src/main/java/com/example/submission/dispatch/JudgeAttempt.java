package com.example.submission.dispatch;

/** Identity of one owner; the token only increases, including claims rejected by an executor. */
public record JudgeAttempt(String taskId, Long submissionId, long round, String owner, long token) { }
