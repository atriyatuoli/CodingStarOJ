package com.example.common.web.auth;

/** Trusted current account facts. Null means confirmed absence or unusable role, never an outage. */
public interface UserIdentityDirectory {
    CurrentUser findIdentity(Long userId);
}
