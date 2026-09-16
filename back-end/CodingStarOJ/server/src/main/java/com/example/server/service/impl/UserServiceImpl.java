package com.example.server.service.impl;

import com.example.common.exception.BusinessException;
import com.example.server.auth.AuthContext;
import com.example.server.auth.CurrentUser;
import com.example.server.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    @Override
    public CurrentUser requireCurrentUser() {
        CurrentUser user = AuthContext.current();
        if (user == null) {
            throw new BusinessException(401, "Login required");
        }
        return user;
    }
}
