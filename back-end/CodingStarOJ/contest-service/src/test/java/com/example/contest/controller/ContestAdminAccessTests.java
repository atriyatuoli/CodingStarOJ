package com.example.contest.controller;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.enums.UserRole;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.RequireRole;
import com.example.contest.mapper.ContestMapper;
import com.example.contest.mapper.ContestProblemMapper;
import com.example.contest.mapper.ContestRegistrationMapper;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemService;

import com.example.contest.service.impl.ContestServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.ZoneId;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Ticket 02: the contest admin surface must answer 404 for anonymous and non-teacher
 * callers. Because the controller carries no role annotation, the 404 can only come from
 * the service gate, which is exactly what these tests pin down.
 */
class ContestAdminAccessTests {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private ContestServiceImpl service;
    private CurrentUserAccess userService;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ContestEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ContestProblemEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ProblemEntity.class);
        userService = mock(CurrentUserAccess.class);
        service = new ContestServiceImpl(
                mock(ContestMapper.class),
                mock(ContestProblemMapper.class),
                mock(ContestRegistrationMapper.class),
                mock(com.example.common.problem.ProblemCatalogDirectory.class),
                mock(com.example.contest.domain.ContestDetailPolicy.class),
                userService,
                Clock.fixed(LocalDateTime.of(2026, 9, 17, 12, 0).atZone(ZONE).toInstant(), ZONE),
                mock(com.example.contest.coordination.contest.ContestChangeCoordinator.class));
    }

    @Test
    void adminControllerCarriesNoRoleAnnotationSoTheAnswerCanNeverBe401Or403() {
        assertThat(ContestAdminController.class.getAnnotation(RequireRole.class)).isNull();
        for (Method method : ContestAdminController.class.getDeclaredMethods()) {
            assertThat(method.getAnnotation(RequireRole.class))
                    .as("no role annotation on %s", method.getName())
                    .isNull();
        }
    }

    @Test
    void anonymousCallerGetsNotFoundInsteadOfUnauthorized() {
        when(userService.requireCurrentUser()).thenThrow(new BusinessException(401, "Login required"));

        assertThatThrownBy(() -> service.requireTeacherAccess())
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
    }

    @Test
    void studentCallerGetsNotFoundInsteadOfForbidden() {
        when(userService.requireCurrentUser())
                .thenReturn(new CurrentUser(2L, "student", "Student", UserRole.STUDENT));

        assertThatThrownBy(() -> service.requireTeacherAccess())
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
    }

    @Test
    void teacherPassesTheAdminGate() {
        when(userService.requireCurrentUser())
                .thenReturn(new CurrentUser(1L, "teacher", "Teacher", UserRole.TEACHER));

        service.requireTeacherAccess();
    }
}
