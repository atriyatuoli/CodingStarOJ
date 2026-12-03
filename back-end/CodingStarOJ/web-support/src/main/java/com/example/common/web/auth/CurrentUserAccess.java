package com.example.common.web.auth;

import com.example.common.exception.BusinessException;
import org.springframework.stereotype.Service;

/** Reads only the validated request identity established by the shared authentication interceptor. */
@Service
public class CurrentUserAccess {
    public CurrentUser requireCurrentUser() {
        CurrentUser user=AuthContext.current();
        if (user==null) throw new BusinessException(401,"Login required");
        return user;
    }
}
