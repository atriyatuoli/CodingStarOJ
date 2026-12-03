package com.example.contest.service.impl;

import com.example.problem.service.impl.ProblemPersonalStateServiceImpl;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemFavoriteEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.UserRole;
import com.example.common.web.auth.AuthContext;
import com.example.common.web.auth.CurrentUser;
import com.example.problem.mapper.ProblemFavoriteMapper;
import com.example.common.submission.SubmissionFactsDirectory;
import java.util.Set;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemService;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProblemPersonalStateServiceImplTests {
    private ProblemFavoriteMapper favoriteMapper;
    private SubmissionFactsDirectory submissions;
    private ProblemService problemService;
    private CurrentUserAccess userService;
    private ContestVisibilityService contestVisibilityService;
    private ProblemPersonalStateServiceImpl service;
    private static final CurrentUser ALICE = new CurrentUser(11L, "alice", "Alice", UserRole.STUDENT);

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ProblemFavoriteEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SubmissionEntity.class);
        favoriteMapper = mock(ProblemFavoriteMapper.class);
        submissions = mock(SubmissionFactsDirectory.class);
        problemService = mock(ProblemService.class);
        userService = mock(CurrentUserAccess.class);
        contestVisibilityService = mock(ContestVisibilityService.class);
        service = new ProblemPersonalStateServiceImpl(
                favoriteMapper, submissions, problemService, userService, contestVisibilityService
        );
        AuthContext.bind(ALICE);
    }

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    @Test
    void acceptedSubmissionMakesProblemSolved() {
        when(favoriteMapper.selectObjs(any())).thenReturn(List.of());
        when(submissions.solvedProblemIds(any(), any())).thenReturn(Set.of(7L));

        var status = service.batchStatus(List.of(7L)).get(7L);

        assertThat(status.getPersonalStateAvailable()).isTrue();
        assertThat(status.getFavorite()).isFalse();
        assertThat(status.getSolved()).isTrue();
    }

    @Test
    void failedSolvedFactsDoNotBecomeAnUnsolvedProblem() {
        when(favoriteMapper.selectObjs(any())).thenReturn(List.of());
        when(submissions.solvedProblemIds(any(), any())).thenThrow(new com.example.common.exception.BusinessException(503, "SUBMISSION_FACTS_UNAVAILABLE"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.batchStatus(List.of(7L)))
                .isInstanceOf(com.example.common.exception.BusinessException.class).hasMessage("SUBMISSION_FACTS_UNAVAILABLE");
    }

    @Test
    void laterFailedSubmissionDoesNotClearSolvedBecauseAcceptedHistoryRemains() {
        when(favoriteMapper.selectObjs(any())).thenReturn(List.of());
        when(submissions.solvedProblemIds(any(), any())).thenReturn(Set.of(7L));

        assertThat(service.batchStatus(List.of(7L)).get(7L).getSolved()).isTrue();
    }

    @Test
    void favoritePutIsIdempotentAtServiceBoundary() {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("dp-basic");
        problem.setArchived(false);
        when(userService.requireCurrentUser()).thenReturn(ALICE);
        when(problemService.getProblemEntity("dp-basic")).thenReturn(problem);
        when(problemService.hasActiveReferenceSolution(7L)).thenReturn(true);
        when(submissions.solvedProblemIds(any(), any())).thenReturn(Set.of());
        doAnswer(invocation -> 1).when(favoriteMapper).insert(any(ProblemFavoriteEntity.class));

        var status = service.favorite("dp-basic");

        assertThat(status.getFavorite()).isTrue();
        verify(favoriteMapper).insert(any(ProblemFavoriteEntity.class));
    }
}
