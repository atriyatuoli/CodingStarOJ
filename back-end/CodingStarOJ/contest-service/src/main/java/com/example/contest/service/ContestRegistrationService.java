package com.example.contest.service;

public interface ContestRegistrationService {
    /**
     * Idempotent self-registration inside the configured registration window.
     *
     * @return true when the caller is registered afterwards, false when the window is closed
     */
    boolean register(Long contestId);

    boolean isRegistered(Long contestId, Long userId);
}