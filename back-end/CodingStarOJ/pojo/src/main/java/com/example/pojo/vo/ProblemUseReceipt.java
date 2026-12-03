package com.example.pojo.vo;

public record ProblemUseReceipt(String operationId, long version, Outcome outcome, String error) {
    public enum Outcome { PREPARED, COMMITTED, ABORTED, REJECTED, SUPERSEDED }
}
