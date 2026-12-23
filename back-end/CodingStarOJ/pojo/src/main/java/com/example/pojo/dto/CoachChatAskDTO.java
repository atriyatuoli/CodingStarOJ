package com.example.pojo.dto;

public record CoachChatAskDTO(String requestId, String question, boolean statement, Long submissionId, String snippet) {}
