package com.example.server.service;

import com.example.server.auth.CurrentUser;

public interface UserService {
    /**
     * @return the authenticated caller, never null.
     * @throws com.example.common.exception.BusinessException 401 when the request has no session identity.
     */
    CurrentUser requireCurrentUser();
}
