package com.example.contest.service.impl;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestRegistrationEntity;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.ContestStatus;
import com.example.pojo.enums.UserRole;
import com.example.common.web.auth.CurrentUser;
import com.example.contest.mapper.ContestMapper;
import com.example.contest.mapper.ContestRegistrationMapper;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ContestRegistrationServiceImplTests {
    private ContestMapper contestMapper;
    private ContestRegistrationMapper contestRegistrationMapper;
    private CurrentUserAccess userService;
    private ContestRegistrationServiceImpl service;

    private static final ZoneId CONTEST_ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 17, 12, 0);
    private static final CurrentUser STUDENT = new CurrentUser(7L, "student", "Student", UserRole.STUDENT);

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ContestRegistrationEntity.class);
        contestMapper = mock(ContestMapper.class);
        contestRegistrationMapper = mock(ContestRegistrationMapper.class);
        userService = mock(CurrentUserAccess.class);
        service = new ContestRegistrationServiceImpl(contestMapper, contestRegistrationMapper, userService,
                Clock.fixed(NOW.atZone(CONTEST_ZONE).toInstant(), CONTEST_ZONE));
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(contestRegistrationMapper.selectCount(any())).thenReturn(0L);
    }

    @Test
    void registerRejectsWhenCurrentTimeOutsideRegistrationWindow() {
        ContestEntity contest = contest(1L, ContestStatus.PUBLISHED);
        contest.setRegistrationStartAt(NOW.plusDays(1));
        contest.setRegistrationEndAt(NOW.plusDays(2));
        when(contestMapper.selectById(1L)).thenReturn(contest);

        assertThatThrownBy(() -> service.register(1L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("REGISTRATION_NOT_OPEN")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(contestRegistrationMapper, never()).insert(any(ContestRegistrationEntity.class));
    }

    @Test
    void registerIsIdempotentWhenAlreadyRegistered() {
        ContestEntity contest = contest(2L, ContestStatus.PUBLISHED);
        when(contestMapper.selectById(2L)).thenReturn(contest);
        when(contestRegistrationMapper.selectCount(any())).thenReturn(1L);

        assertThat(service.register(2L)).isTrue();

        verify(contestRegistrationMapper, never()).insert(any(ContestRegistrationEntity.class));
    }

    @Test
    void duplicateKeyDuringInsertIsStillSuccess() {
        ContestEntity contest = contest(3L, ContestStatus.PUBLISHED);
        when(contestMapper.selectById(3L)).thenReturn(contest);
        when(contestRegistrationMapper.insert(any(ContestRegistrationEntity.class)))
                .thenThrow(new DuplicateKeyException("duplicate"));

        assertThat(service.register(3L)).isTrue();
    }

    @Test
    void cancelledContestCannotBeRegistered() {
        ContestEntity contest = contest(4L, ContestStatus.CANCELLED);
        when(contestMapper.selectById(4L)).thenReturn(contest);

        assertThatThrownBy(() -> service.register(4L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(contestRegistrationMapper, never()).insert(any(ContestRegistrationEntity.class));
    }

    @Test
    void registerWritesRowInsideOpenWindow() {
        ContestEntity contest = contest(5L, ContestStatus.PUBLISHED);
        when(contestMapper.selectById(5L)).thenReturn(contest);

        assertThat(service.register(5L)).isTrue();

        ArgumentCaptor<ContestRegistrationEntity> row = ArgumentCaptor.forClass(ContestRegistrationEntity.class);
        verify(contestRegistrationMapper).insert(row.capture());
        assertThat(row.getValue().getContestId()).isEqualTo(5L);
        assertThat(row.getValue().getUserId()).isEqualTo(STUDENT.userId());
        assertThat(row.getValue().getCreatedAt()).isNotNull();
    }

    @Test
    void isRegisteredReturnsFalseWithoutUserId() {
        assertThat(service.isRegistered(9L, null)).isFalse();
        verify(contestRegistrationMapper, never()).selectCount(any());
    }

    /** registration_start_at is inclusive: registering exactly at the boundary succeeds. */
    @Test
    void registrationWindowIncludesStartAt() {
        ContestEntity contest = contest(6L, ContestStatus.PUBLISHED);
        contest.setRegistrationStartAt(NOW);
        contest.setRegistrationEndAt(NOW.plusHours(1));
        when(contestMapper.selectById(6L)).thenReturn(contest);

        assertThat(service.register(6L)).isTrue();

        ArgumentCaptor<ContestRegistrationEntity> row = ArgumentCaptor.forClass(ContestRegistrationEntity.class);
        verify(contestRegistrationMapper).insert(row.capture());
        assertThat(row.getValue().getCreatedAt()).isEqualTo(NOW);
    }

    /** registration_end_at is exclusive: registering exactly at the boundary is rejected. */
    @Test
    void registrationWindowExcludesEndAt() {
        ContestEntity contest = contest(7L, ContestStatus.PUBLISHED);
        contest.setRegistrationStartAt(NOW.minusHours(1));
        contest.setRegistrationEndAt(NOW);
        when(contestMapper.selectById(7L)).thenReturn(contest);

        assertThatThrownBy(() -> service.register(7L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(contestRegistrationMapper, never()).insert(any(ContestRegistrationEntity.class));
    }
    private ContestEntity contest(Long id, ContestStatus status) {
        ContestEntity contest = new ContestEntity();
        contest.setId(id);
        contest.setTitle("竞赛");
        contest.setDescription("描述");
        contest.setScoringMode(ContestScoringMode.ICPC.name());
        contest.setStatus(status.name());
        contest.setStartAt(NOW.plusDays(3));
        contest.setEndAt(NOW.plusDays(4));
        contest.setRegistrationStartAt(NOW.minusHours(1));
        contest.setRegistrationEndAt(NOW.plusHours(1));
        contest.setCreatedBy(1L);
        contest.setCreatedAt(NOW);
        contest.setUpdatedAt(NOW);
        return contest;
    }
}
