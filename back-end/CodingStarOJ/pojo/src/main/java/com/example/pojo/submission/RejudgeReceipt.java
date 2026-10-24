package com.example.pojo.submission;

public record RejudgeReceipt(String requestId, Outcome outcome) {
    public enum Outcome { PENDING, APPLIED, SUPERSEDED }
}
