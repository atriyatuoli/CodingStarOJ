package com.example.server.service.impl;

import com.example.common.auth.PasswordHasher;
import com.example.common.exception.BusinessException;
import com.example.common.properties.AuthProperties;
import com.example.pojo.dto.LoginDTO;
import com.example.pojo.entity.UserEntity;
import com.example.pojo.enums.UserRole;
import com.example.server.auth.AuthContext;
import com.example.server.auth.LoginRateLimiter;
import com.example.server.mapper.UserMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Covers the two things that keep an unauthenticated caller from spending server CPU at will:
 * the failed-attempt lockout and the password length ceiling. Both have to take effect before
 * PBKDF2 runs, or they achieve nothing.
 */
class AuthServiceImplLoginTests {
    private static final String CORRECT_PASSWORD = "student123";
    private static final String STORED_HASH = PasswordHasher.hash(CORRECT_PASSWORD);

    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private UserMapper userMapper;
    private AuthProperties properties;
    private AuthServiceImpl service;

    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        properties = new AuthProperties();
        properties.setMaxLoginFailures(2);
        properties.setLoginLockoutMinutes(15);
        service = new AuthServiceImpl(userMapper, properties, new LoginRateLimiter(properties, clock::get));
    }

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    private MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.1");
        return request;
    }

    private LoginDTO credentials(String username, String password) {
        LoginDTO dto = new LoginDTO();
        dto.setUsername(username);
        dto.setPassword(password);
        return dto;
    }

    private void givenTheAccountExists() {
        UserEntity user = new UserEntity();
        user.setId(1L);
        user.setUsername("student");
        user.setNickname("学生");
        user.setPasswordHash(STORED_HASH);
        user.setRole(UserRole.STUDENT.name());
        when(userMapper.selectOne(any())).thenReturn(user);
    }

    private void attemptWrongPassword() {
        assertThatThrownBy(() -> service.login(credentials("student", "wrong"), request()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(401));
    }

    @Test
    void loginStoresOnlyVersionedScalarIdentityAndRotatesTheAnonymousSession() {
        givenTheAccountExists();
        MockHttpServletRequest request = request();
        var anonymousSession = request.getSession(true);
        String previousId = anonymousSession.getId();

        var user = service.login(credentials("student", CORRECT_PASSWORD), request);

        assertThat(user.getUsername()).isEqualTo("student");
        assertThat(request.getSession(false).getId()).isNotEqualTo(previousId);
        assertThat(request.getSession(false).getAttribute("codingstar.auth.version")).isEqualTo("1");
        assertThat(request.getSession(false).getAttribute("codingstar.auth.userId")).isEqualTo("1");
        assertThat(request.getSession(false).getAttribute("CODINGSTAR_CURRENT_USER")).isNull();
        assertThat(request.getSession(false).getMaxInactiveInterval()).isEqualTo(43_200);
    }

    /**
     * register() enforces both bounds; login() must enforce the upper one too, or an anonymous
     * caller can hand PBKDF2 an arbitrarily long string. No lookup means no hashing either,
     * since the hash comparison happens after the row is fetched.
     */
    @Test
    void anOverlongPasswordIsRejectedWithoutTouchingTheDatabase() {
        String password = "x".repeat(properties.getMaxPasswordLength() + 1);

        assertThatThrownBy(() -> service.login(credentials("student", password), request()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));

        verifyNoInteractions(userMapper);
    }

    /** No lower bound on login: an account created under an older policy must still get in. */
    @Test
    void aShortLegacyPasswordIsNotRejectedOutright() {
        UserEntity user = new UserEntity();
        user.setId(1L);
        user.setUsername("legacy");
        user.setPasswordHash(PasswordHasher.hash("abc"));
        user.setRole(UserRole.STUDENT.name());
        when(userMapper.selectOne(any())).thenReturn(user);

        assertThatCode(() -> service.login(credentials("legacy", "abc"), request())).doesNotThrowAnyException();
    }

    @Test
    void repeatedWrongPasswordsLockTheAccountOut() {
        givenTheAccountExists();

        attemptWrongPassword();
        attemptWrongPassword();

        assertThatThrownBy(() -> service.login(credentials("student", "wrong"), request()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(429));
    }

    /** A locked caller must cost nothing: no row fetch, and therefore no hash comparison. */
    @Test
    void aLockedCallerNeverReachesTheDatabase() {
        givenTheAccountExists();
        attemptWrongPassword();
        attemptWrongPassword();

        assertThatThrownBy(() -> service.login(credentials("student", "wrong"), request()))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.login(credentials("student", CORRECT_PASSWORD), request()))
                .isInstanceOf(BusinessException.class);

        verify(userMapper, times(2)).selectOne(any());
    }

    @Test
    void theCorrectPasswordWorksAgainOnceTheLockoutExpires() {
        givenTheAccountExists();
        attemptWrongPassword();
        attemptWrongPassword();

        clock.addAndGet(16L * 60_000L);

        assertThatCode(() -> service.login(credentials("student", CORRECT_PASSWORD), request()))
                .doesNotThrowAnyException();
    }

    @Test
    void aSuccessfulLoginResetsTheFailureCount() {
        givenTheAccountExists();
        attemptWrongPassword();
        service.login(credentials("student", CORRECT_PASSWORD), request());

        // Without the reset this second failure would be the second in a row and trip the lockout.
        attemptWrongPassword();
        assertThatCode(() -> service.login(credentials("student", CORRECT_PASSWORD), request()))
                .doesNotThrowAnyException();
    }
}
