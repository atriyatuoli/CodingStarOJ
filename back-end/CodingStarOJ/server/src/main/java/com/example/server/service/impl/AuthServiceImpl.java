package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.auth.PasswordHasher;
import com.example.common.auth.SessionIdentity;
import com.example.common.exception.BusinessException;
import com.example.common.properties.AuthProperties;
import com.example.pojo.dto.LoginDTO;
import com.example.pojo.dto.RegisterDTO;
import com.example.pojo.entity.UserEntity;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.CurrentUserVO;
import com.example.server.auth.AuthContext;
import com.example.server.auth.CurrentUser;
import com.example.server.auth.LoginRateLimiter;
import com.example.server.mapper.UserMapper;
import com.example.server.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{3,32}$");

    private final UserMapper userMapper;
    private final AuthProperties authProperties;
    private final LoginRateLimiter loginRateLimiter;

    @Override
    public CurrentUserVO register(RegisterDTO request, HttpServletRequest httpRequest) {
        if (request == null) throw new BusinessException(400, "request body is required");

        String username = trimToNull(request.getUsername());
        if (username == null) throw new BusinessException(400, "username is required");
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            throw new BusinessException(400, "username must be 3-32 characters of letters, digits or underscore");
        }

        String password = request.getPassword();
        if (password == null || password.isBlank()) throw new BusinessException(400, "password is required");
        if (password.length() < authProperties.getMinPasswordLength()) {
            throw new BusinessException(400, "password must be at least " + authProperties.getMinPasswordLength() + " characters");
        }
        if (password.length() > authProperties.getMaxPasswordLength()) {
            throw new BusinessException(400, "password is too long");
        }

        UserRole role = request.getRole() == null ? UserRole.STUDENT : request.getRole();
        if (role == UserRole.TEACHER) {
            String expected = authProperties.getTeacherInviteCode();
            if (expected == null || expected.isBlank()) {
                throw new BusinessException(403, "Teacher registration is disabled");
            }
            if (!expected.equals(trimToNull(request.getTeacherInviteCode()))) {
                throw new BusinessException(403, "Invalid teacher invite code");
            }
        }

        String nickname = trimToNull(request.getNickname());
        if (nickname == null) nickname = username;
        if (nickname.length() > 64) throw new BusinessException(400, "nickname is too long");

        if (userMapper.selectCount(Wrappers.<UserEntity>lambdaQuery().eq(UserEntity::getUsername, username)) > 0) {
            throw new BusinessException(409, "Username is already taken");
        }

        LocalDateTime now = LocalDateTime.now();
        UserEntity user = new UserEntity();
        user.setUsername(username);
        user.setNickname(nickname);
        user.setPasswordHash(PasswordHasher.hash(password));
        user.setRole(role.name());
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException ex) {
            // The unique index on username is the authority; a concurrent register can pass the check above.
            throw new BusinessException(409, "Username is already taken");
        }

        return startSession(httpRequest, user);
    }

    @Override
    public CurrentUserVO login(LoginDTO request, HttpServletRequest httpRequest) {
        if (request == null) throw new BusinessException(400, "request body is required");
        String username = trimToNull(request.getUsername());
        String password = request.getPassword();
        if (username == null || password == null || password.isEmpty()) {
            throw new BusinessException(400, "username and password are required");
        }
        // Upper bound only. The minimum is register()'s business: an account created under an
        // older policy may hold a shorter password and must still be able to log in. The maximum
        // has to be here too, so an unauthenticated caller cannot feed PBKDF2 an unbounded string.
        if (password.length() > authProperties.getMaxPasswordLength()) {
            throw new BusinessException(400, "password is too long");
        }

        String clientIp = clientIp(httpRequest);
        // Ahead of the lookup and the hash, so a throttled caller costs us neither.
        loginRateLimiter.checkNotLocked(username, clientIp);

        UserEntity user = userMapper.selectOne(Wrappers.<UserEntity>lambdaQuery().eq(UserEntity::getUsername, username));
        // Same message for unknown user and wrong password so the response cannot be used to enumerate accounts.
        if (user == null || !PasswordHasher.matches(password, user.getPasswordHash())) {
            loginRateLimiter.recordFailure(username, clientIp);
            throw new BusinessException(401, "Incorrect username or password");
        }
        loginRateLimiter.recordSuccess(username);
        if (UserRole.from(user.getRole()) == null) {
            throw new BusinessException(403, "Account has no usable role, contact an administrator");
        }
        return startSession(httpRequest, user);
    }

    /**
     * Only {@code getRemoteAddr()}. {@code X-Forwarded-For} is caller-controlled and there is no
     * trusted-proxy parsing here, so honouring it directly would let an attacker sidestep the
     * per-IP cap. GatewayForwardingFilter accepts the gateway-observed numeric address only after
     * checking its separate credential; unsigned direct requests retain their actual remote address.
     */
    private String clientIp(HttpServletRequest httpRequest) {
        String address = httpRequest == null ? null : httpRequest.getRemoteAddr();
        return address == null || address.isBlank() ? "unknown" : address;
    }

    @Override
    public void logout(HttpServletRequest httpRequest) {
        HttpSession session = httpRequest.getSession(false);
        if (session != null) session.invalidate();
        AuthContext.clear();
    }

    @Override
    public CurrentUserVO currentUser() {
        CurrentUser user = AuthContext.current();
        if (user == null) throw new BusinessException(401, "Login required");
        return new CurrentUserVO(user.userId(), user.username(), user.nickname(), user.role());
    }

    private CurrentUserVO startSession(HttpServletRequest httpRequest, UserEntity user) {
        UserRole role = UserRole.from(user.getRole());
        CurrentUser principal = new CurrentUser(user.getId(), user.getUsername(), user.getNickname(), role);

        // Rotate the session id on privilege change to avoid session fixation.
        HttpSession existing = httpRequest.getSession(false);
        if (existing != null) existing.invalidate();
        HttpSession session = httpRequest.getSession(true);
        SessionIdentity.write(session, principal.userId());
        session.setMaxInactiveInterval(authProperties.getSessionTimeoutMinutes() * 60);

        AuthContext.bind(principal);
        return new CurrentUserVO(principal.userId(), principal.username(), principal.nickname(), principal.role());
    }

    private String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
