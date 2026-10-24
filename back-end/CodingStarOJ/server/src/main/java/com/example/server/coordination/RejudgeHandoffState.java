package com.example.server.coordination;

public record RejudgeHandoffState(Long problemId,long issued,long pending) {
    public static final RejudgeHandoffState EMPTY=new RejudgeHandoffState(null,0,0);
}
