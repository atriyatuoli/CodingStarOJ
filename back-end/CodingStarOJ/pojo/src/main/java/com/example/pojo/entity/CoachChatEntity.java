package com.example.pojo.entity;

public record CoachChatEntity(String id, long userId, long problemId, String problemKey,
                              String disclosure, long expiresAt) {}
