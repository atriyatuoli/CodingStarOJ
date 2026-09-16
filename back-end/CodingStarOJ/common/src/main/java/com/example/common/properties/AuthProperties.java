package com.example.common.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "auth")
public class AuthProperties {
    /**
     * Invite code required to register a TEACHER account. Blank disables teacher self-registration.
     */
    private String teacherInviteCode = "";
    private int minPasswordLength = 6;
    private int maxPasswordLength = 128;
    private int sessionTimeoutMinutes = 720;

    /** Consecutive failed logins for one username before that username is locked out. */
    private int maxLoginFailures = 5;

    /**
     * Failed logins from one client IP before that IP is locked out, which is what stops an
     * attacker rotating usernames. 0 disables the per-IP counter.
     */
    private int maxLoginFailuresPerIp = 30;

    /** Doubles as the lockout duration and as the window a failure counter survives without new failures. */
    private int loginLockoutMinutes = 15;

    public String getTeacherInviteCode() {
        return teacherInviteCode;
    }

    public void setTeacherInviteCode(String teacherInviteCode) {
        this.teacherInviteCode = teacherInviteCode;
    }

    public int getMinPasswordLength() {
        return minPasswordLength;
    }

    public void setMinPasswordLength(int minPasswordLength) {
        this.minPasswordLength = minPasswordLength;
    }

    public int getMaxPasswordLength() {
        return maxPasswordLength;
    }

    public void setMaxPasswordLength(int maxPasswordLength) {
        this.maxPasswordLength = maxPasswordLength;
    }

    public int getSessionTimeoutMinutes() {
        return sessionTimeoutMinutes;
    }

    public void setSessionTimeoutMinutes(int sessionTimeoutMinutes) {
        this.sessionTimeoutMinutes = sessionTimeoutMinutes;
    }

    public int getMaxLoginFailures() {
        return maxLoginFailures;
    }

    public void setMaxLoginFailures(int maxLoginFailures) {
        this.maxLoginFailures = maxLoginFailures;
    }

    public int getMaxLoginFailuresPerIp() {
        return maxLoginFailuresPerIp;
    }

    public void setMaxLoginFailuresPerIp(int maxLoginFailuresPerIp) {
        this.maxLoginFailuresPerIp = maxLoginFailuresPerIp;
    }

    public int getLoginLockoutMinutes() {
        return loginLockoutMinutes;
    }

    public void setLoginLockoutMinutes(int loginLockoutMinutes) {
        this.loginLockoutMinutes = loginLockoutMinutes;
    }
}
