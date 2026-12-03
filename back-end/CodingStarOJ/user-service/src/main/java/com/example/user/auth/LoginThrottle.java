package com.example.user.auth;

public interface LoginThrottle {
    void checkNotLocked(String username, String clientIp);
    void recordFailure(String username, String clientIp);
    void recordSuccess(String username);
}
