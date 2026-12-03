package com.example.user.auth;

import com.example.common.web.auth.AuthContextFilter;

import com.example.common.web.auth.AuthInterceptor;

import com.example.common.web.auth.RequireRole;

import com.example.common.web.auth.CurrentUser;

import com.example.common.web.auth.AuthContext;

import com.example.common.exception.BusinessException;
import com.example.common.auth.SessionIdentity;
import com.example.pojo.entity.UserEntity;
import com.example.pojo.enums.UserRole;
import com.example.user.mapper.UserMapper;
import com.example.user.identity.LocalUserIdentityDirectory;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AuthInterceptorTests {
    private final AuthInterceptor interceptor = new AuthInterceptor();
    private final UserMapper userMapper = mock(UserMapper.class);
    private final AuthContextFilter filter = new AuthContextFilter(new LocalUserIdentityDirectory(userMapper));
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    private static final CurrentUser STUDENT = new CurrentUser(1L, "student", "学生", UserRole.STUDENT);
    private static final CurrentUser TEACHER = new CurrentUser(2L, "teacher", "教师", UserRole.TEACHER);

    @BeforeEach
    void accountFacts() {
        for (CurrentUser identity : new CurrentUser[]{STUDENT, TEACHER}) {
            UserEntity user = new UserEntity();
            user.setId(identity.userId());
            user.setUsername(identity.username());
            user.setNickname(identity.nickname());
            user.setRole(identity.role().name());
            when(userMapper.selectById(identity.userId())).thenReturn(user);
        }
    }

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    @SuppressWarnings("unused")
    static class OpenController {
        public void open() {
        }
    }

    @RequireRole
    @SuppressWarnings("unused")
    static class LoginRequiredController {
        public void anyRole() {
        }
    }

    @RequireRole(UserRole.TEACHER)
    @SuppressWarnings("unused")
    static class TeacherOnlyController {
        public void teacherOnly() {
        }

        @RequireRole(UserRole.STUDENT)
        public void studentOverride() {
        }
    }

    private HandlerMethod handler(Class<?> type, String method) throws Exception {
        return new HandlerMethod(type.getDeclaredConstructor().newInstance(), type.getMethod(method));
    }

    @Test
    void unannotatedHandlerStaysPublic() throws Exception {
        assertThat(interceptor.preHandle(new MockHttpServletRequest(), response, handler(OpenController.class, "open"))).isTrue();
    }

    /** A class-level @RequireRole must apply to methods that carry no annotation of their own. */
    @Test
    void classLevelAnnotationRejectsAnonymousCallers() throws Exception {
        assertThatThrownBy(() -> interceptor.preHandle(new MockHttpServletRequest(), response, handler(TeacherOnlyController.class, "teacherOnly")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(401));
    }

    @Test
    void studentIsRejectedFromTeacherOnlyHandler() throws Exception {
        AuthContext.bind(STUDENT);
        assertThatThrownBy(() -> interceptor.preHandle(new MockHttpServletRequest(), response, handler(TeacherOnlyController.class, "teacherOnly")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(403));
    }

    @Test
    void teacherPassesTeacherOnlyHandler() throws Exception {
        AuthContext.bind(TEACHER);
        assertThat(interceptor.preHandle(new MockHttpServletRequest(), response, handler(TeacherOnlyController.class, "teacherOnly"))).isTrue();
    }

    @Test
    void bareRequireRoleAcceptsAnyAuthenticatedRole() throws Exception {
        AuthContext.bind(STUDENT);
        assertThat(interceptor.preHandle(new MockHttpServletRequest(), response, handler(LoginRequiredController.class, "anyRole"))).isTrue();
        AuthContext.bind(TEACHER);
        assertThat(interceptor.preHandle(new MockHttpServletRequest(), response, handler(LoginRequiredController.class, "anyRole"))).isTrue();
    }

    @Test
    void methodAnnotationOverridesClassAnnotation() throws Exception {
        AuthContext.bind(STUDENT);
        assertThat(interceptor.preHandle(new MockHttpServletRequest(), response, handler(TeacherOnlyController.class, "studentOverride"))).isTrue();
        AuthContext.bind(TEACHER);
        assertThatThrownBy(() -> interceptor.preHandle(new MockHttpServletRequest(), response, handler(TeacherOnlyController.class, "studentOverride")))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void filterBindsSessionIdentity() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        HttpSession session = request.getSession(true);
        SessionIdentity.write(session, TEACHER.userId());

        filter.doFilter(request, response, (req, res) ->
                assertThat(AuthContext.current()).isEqualTo(TEACHER));
    }

    @Test
    void filterLeavesNoIdentityForAnonymousRequests() throws Exception {
        filter.doFilter(new MockHttpServletRequest(), response, (req, res) ->
                assertThat(AuthContext.current()).isNull());
    }

    /**
     * Spring skips an interceptor's afterCompletion when preHandle throws, which is exactly the
     * 401/403 path. The filter's finally block is what keeps a rejected request from leaving a
     * bound identity behind on a pooled thread for the next caller to inherit.
     */
    @Test
    void identityIsClearedEvenWhenTheRequestIsRejected() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        SessionIdentity.write(request.getSession(true), STUDENT.userId());

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            throw new BusinessException(403, "denied");
        })).isInstanceOf(BusinessException.class);

        assertThat(AuthContext.current()).isNull();
    }

    @Test
    void nonHandlerMethodRequestsArePassedThrough() {
        assertThatCode(() -> interceptor.preHandle(new MockHttpServletRequest(), response, new Object()))
                .doesNotThrowAnyException();
    }
}
