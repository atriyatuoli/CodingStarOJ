package com.example.pojo.submission;

public record EvaluationChangeReceipt(String requestId, String outcome, long total,
                                      long completed, long superseded, long pending) { }
