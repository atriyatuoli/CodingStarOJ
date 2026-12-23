package com.example.pojo.vo;

public record CoachSessionEligibilityVO(
        boolean available, String reason, String sessionId, String providerDisclosure, long serverTimeMillis
) {}
