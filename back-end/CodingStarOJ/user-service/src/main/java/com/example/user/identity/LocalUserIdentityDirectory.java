package com.example.user.identity;

import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.pojo.enums.UserRole;
import com.example.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** The user owner alone reads account facts; no role or credentials are stored in sessions. */
@Service
@RequiredArgsConstructor
public class LocalUserIdentityDirectory implements UserIdentityDirectory {
    private final UserMapper userMapper;

    @Override
    public CurrentUser findIdentity(Long userId) {
        var user = userId == null ? null : userMapper.selectById(userId);
        UserRole role = user == null ? null : UserRole.from(user.getRole());
        return role == null ? null : new CurrentUser(user.getId(), user.getUsername(), user.getNickname(), role);
    }
}
