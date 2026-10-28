package com.example.contest.coordination;

public record RejudgeHandoffState(Long problemId,long issued,long pending) {
    public static final RejudgeHandoffState EMPTY=new RejudgeHandoffState(null,0,0);
}
