package com.example.pojo.entity;

public record CoachChatTurnEntity(long seq, String requestId, String question, boolean statementRef,
                                  Long submissionId, String snippet, String status,
                                  String message, String idea, String goal, String answerMode) {}
