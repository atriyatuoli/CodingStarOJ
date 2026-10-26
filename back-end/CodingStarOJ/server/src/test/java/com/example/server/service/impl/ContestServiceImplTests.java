package com.example.server.service.impl;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.exception.BusinessException;
import com.example.pojo.dto.ContestProblemInputDTO;
import com.example.pojo.dto.SaveContestDTO;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.enums.ContestPhase;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.ContestStatus;
import com.example.pojo.enums.ProblemPublicationStatus;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ContestAdminVO;
import com.example.pojo.vo.ContestDetailVO;
import com.example.common.web.auth.CurrentUser;
import com.example.server.mapper.ContestMapper;
import com.example.server.mapper.ContestProblemMapper;
import com.example.server.mapper.ContestRegistrationMapper;
import com.example.server.mapper.ProblemMapper;
import com.example.server.mapper.ProblemSolutionMapper;
import com.example.pojo.entity.TestCaseEntity;
import com.example.server.contest.ContestDetailPolicy;
import com.example.server.service.ProblemService;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ContestServiceImplTests {
    private ContestMapper contestMapper;
    private ContestProblemMapper contestProblemMapper;
    private ContestRegistrationMapper contestRegistrationMapper;
    private ProblemMapper problemMapper;
    private ProblemSolutionMapper problemSolutionMapper;
    private CurrentUserAccess userService;
    private ProblemService problemService;
    private ContestDetailPolicy contestVisibilityService;
    private ContestServiceImpl service;
    private Clock clock;

    private static final ZoneId CONTEST_ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 17, 12, 0);
    private static final CurrentUser TEACHER = new CurrentUser(1L, "teacher", "Teacher", UserRole.TEACHER);

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ContestEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ContestProblemEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ProblemEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ProblemSolutionEntity.class);

        contestMapper = mock(ContestMapper.class);
        contestProblemMapper = mock(ContestProblemMapper.class);
        contestRegistrationMapper = mock(ContestRegistrationMapper.class);
        problemMapper = mock(ProblemMapper.class);
        problemSolutionMapper = mock(ProblemSolutionMapper.class);
        userService = mock(CurrentUserAccess.class);
        problemService = mock(ProblemService.class);
        contestVisibilityService = mock(ContestDetailPolicy.class);
        clock = Clock.fixed(NOW.atZone(CONTEST_ZONE).toInstant(), CONTEST_ZONE);
        service = new ContestServiceImpl(contestMapper, contestProblemMapper, contestRegistrationMapper,
                new LegacyProblemCatalogFixture(problemMapper, problemSolutionMapper, problemService, null),
                contestVisibilityService, userService, clock);
        when(problemService.hasActiveReferenceSolution(anyLong())).thenReturn(true);
        when(problemService.listTestCases(anyLong())).thenReturn(List.of(hiddenCase()));

        when(userService.requireCurrentUser()).thenReturn(TEACHER);
        when(contestMapper.selectById(anyLong())).thenAnswer(invocation -> null);
        when(contestProblemMapper.selectList(any())).thenReturn(List.of());
        when(contestProblemMapper.selectCount(any())).thenReturn(0L);
        when(contestRegistrationMapper.selectCount(any())).thenReturn(0L);
        when(problemSolutionMapper.selectCount(any())).thenReturn(1L);
        when(problemMapper.selectOne(any())).thenAnswer(invocation -> null);
        // Published-window updates go through a CAS mapper statement; tests opt in explicitly.
        when(contestMapper.updateMutableFieldsIfEndAtUnchanged(
                anyLong(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
    }
    @Test
    void createForIcpcForcesEveryScoreToOne() {
        SaveContestDTO request = request(ContestScoringMode.ICPC, problem("p1", 37));
        when(problemMapper.selectOne(any())).thenReturn(problem(11L, "p1"));
        assignContestId(100L);

        ContestAdminVO result = service.create(request);

        ArgumentCaptor<ContestProblemEntity> row = ArgumentCaptor.forClass(ContestProblemEntity.class);
        verify(contestProblemMapper).insert(row.capture());
        assertThat(row.getValue().getContestId()).isEqualTo(100L);
        assertThat(row.getValue().getProblemId()).isEqualTo(11L);
        assertThat(row.getValue().getOrderIndex()).isEqualTo(1);
        assertThat(row.getValue().getScore()).isEqualTo(1);
        assertThat(result.getStatus()).isEqualTo(ContestStatus.DRAFT);
        assertThat(result.getScoringMode()).isEqualTo(ContestScoringMode.ICPC);
    }

    @Test
    void createForIoiKeepsTeacherProvidedScore() {
        SaveContestDTO request = request(ContestScoringMode.IOI, problem("p1", 250));
        when(problemMapper.selectOne(any())).thenReturn(problem(11L, "p1"));
        assignContestId(101L);

        service.create(request);

        ArgumentCaptor<ContestProblemEntity> row = ArgumentCaptor.forClass(ContestProblemEntity.class);
        verify(contestProblemMapper).insert(row.capture());
        assertThat(row.getValue().getScore()).isEqualTo(250);
    }

    @Test
    void createRejectsEndAtNotAfterStartAt() {
        SaveContestDTO request = request(ContestScoringMode.ICPC, problem("p1", 1));
        request.setEndAt(request.getStartAt().minusMinutes(1));

        assertThatThrownBy(() -> service.create(request))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));

        verify(contestMapper, never()).insert(any(ContestEntity.class));
    }

    @Test
    void createRejectsNonPositiveIoiScore() {
        SaveContestDTO request = request(ContestScoringMode.IOI, problem("p1", 0));
        when(problemMapper.selectOne(any())).thenReturn(problem(11L, "p1"));

        assertThatThrownBy(() -> service.create(request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("SCORE_OUT_OF_RANGE")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));

        verify(contestMapper, never()).insert(any(ContestEntity.class));
    }

    @Test
    void createRejectsDuplicateProblemKey() {
        SaveContestDTO request = request(ContestScoringMode.ICPC, problem("p1", 1), problem("p1", 1));
        when(problemMapper.selectOne(any())).thenReturn(problem(11L, "p1"));

        assertThatThrownBy(() -> service.create(request))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(contestMapper, never()).insert(any(ContestEntity.class));
    }

    @Test
    void draftAcceptsEmptyProblemList() {
        SaveContestDTO request = request(ContestScoringMode.ICPC);
        assignContestId(102L);

        ContestAdminVO result = service.create(request);

        assertThat(result.getStatus()).isEqualTo(ContestStatus.DRAFT);
        assertThat(result.getProblems()).isEmpty();
        verify(contestMapper).insert(any(ContestEntity.class));
    }

    @Test
    void publishRejectsDraftWithoutProblems() {
        SaveContestDTO request = request(ContestScoringMode.ICPC);
        ContestEntity draft = contest(200L, ContestStatus.DRAFT, futureStart(), futureStart().plusHours(2));
        when(contestMapper.lockById(200L)).thenReturn(200L);
        when(contestMapper.selectById(200L)).thenReturn(draft);
        when(contestProblemMapper.selectList(any())).thenReturn(List.of());

        assertThatThrownBy(() -> service.publish(200L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("CONTEST_HAS_NO_PROBLEM")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(contestMapper, never()).updateById(any(ContestEntity.class));
    }
    /**
     * A problem may be referenced by several contests at once. Publishing must therefore NOT be
     * blocked by an existing reference; only data readiness gates it (spec: same problem in many
     * contests, hidden-first union).
     */
    @Test
    void publishAllowsAProblemAlreadyReferencedByAnotherLiveContest() {
        ContestEntity draft = contest(200L, ContestStatus.DRAFT, futureStart(), futureStart().plusHours(2));
        when(contestMapper.lockById(200L)).thenReturn(200L);
        when(contestMapper.selectById(200L)).thenReturn(draft);
        when(contestProblemMapper.selectList(any()))
                .thenReturn(List.of(contestProblem(200L, 11L, 1, 1)));
        when(problemMapper.lockById(11L)).thenReturn(11L);
        when(problemMapper.selectById(11L)).thenReturn(problem(11L, "p1"));

        assertThat(service.publish(200L).getStatus()).isEqualTo(ContestStatus.PUBLISHED);
        verify(contestMapper).updateById(any(ContestEntity.class));
    }

    /** A release must fail closed when the problem has no hidden test case to judge with. */
    @Test
    void publishRejectsProblemWithoutHiddenTestCase() {
        ContestEntity draft = contest(202L, ContestStatus.DRAFT, futureStart(), futureStart().plusHours(2));
        when(contestMapper.lockById(202L)).thenReturn(202L);
        when(contestMapper.selectById(202L)).thenReturn(draft);
        when(contestProblemMapper.selectList(any()))
                .thenReturn(List.of(contestProblem(202L, 11L, 1, 1)));
        when(problemMapper.lockById(11L)).thenReturn(11L);
        when(problemMapper.selectById(11L)).thenReturn(problem(11L, "p1"));
        when(problemService.listTestCases(anyLong())).thenReturn(List.of(sampleCase()));

        assertThatThrownBy(() -> service.publish(202L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("CONTEST_PROBLEM_NOT_READY")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(contestMapper, never()).updateById(any(ContestEntity.class));
    }

    @Test
    void publishRejectsProblemWithoutActiveReferenceSolution() {
        ContestEntity draft = contest(201L, ContestStatus.DRAFT, futureStart(), futureStart().plusHours(2));
        when(contestMapper.lockById(201L)).thenReturn(201L);
        when(contestMapper.selectById(201L)).thenReturn(draft);
        when(contestProblemMapper.selectList(any()))
                .thenReturn(List.of(contestProblem(201L, 11L, 1, 1)));
        when(problemMapper.lockById(11L)).thenReturn(11L);
        when(problemMapper.selectById(11L)).thenReturn(problem(11L, "p1"));
        when(problemService.hasActiveReferenceSolution(anyLong())).thenReturn(false);

        assertThatThrownBy(() -> service.publish(201L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(contestMapper, never()).updateById(any(ContestEntity.class));
    }

    @Test
    void publishedUpdateRejectsChangedProblemSet() {
        ContestEntity published = contest(202L, ContestStatus.PUBLISHED, futureStart(), futureStart().plusHours(2));
        when(contestMapper.lockById(202L)).thenReturn(202L);
        when(contestMapper.selectById(202L)).thenReturn(published);
        when(contestProblemMapper.selectList(any()))
                .thenReturn(List.of(contestProblem(202L, 11L, 1, 1)));
        when(problemMapper.selectOne(any())).thenReturn(problem(22L, "p2"));
        SaveContestDTO request = new SaveContestDTO();
        request.setProblems(List.of(problem("p2", 1)));

        assertThatThrownBy(() -> service.update(202L, request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不可修改")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(contestMapper, never()).updateById(any(ContestEntity.class));
    }

    @Test
    void publishedUpdateAllowsTitleAndLaterEndAt() {
        LocalDateTime start = futureStart();
        ContestEntity published = contest(203L, ContestStatus.PUBLISHED, start, start.plusHours(2));
        when(contestMapper.lockById(203L)).thenReturn(203L);
        when(contestMapper.selectById(203L)).thenReturn(published);
        SaveContestDTO request = new SaveContestDTO();
        request.setTitle("新标题");
        request.setEndAt(start.plusHours(4));

        ContestAdminVO result = service.update(203L, request);

        verify(contestMapper).updateMutableFieldsIfEndAtUnchanged(
                org.mockito.ArgumentMatchers.eq(203L),
                org.mockito.ArgumentMatchers.eq(start.plusHours(2)),
                org.mockito.ArgumentMatchers.eq(start.plusHours(4)),
                org.mockito.ArgumentMatchers.eq("新标题"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        assertThat(result.getContestId()).isEqualTo(203L);
    }


    @Test
    void cancelRejectsAlreadyStartedContest() {
        ContestEntity published = contest(204L, ContestStatus.PUBLISHED,
                NOW.minusMinutes(5), NOW.plusHours(2));
        when(contestMapper.lockById(204L)).thenReturn(204L);
        when(contestMapper.selectById(204L)).thenReturn(published);

        assertThatThrownBy(() -> service.cancel(204L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("CONTEST_ALREADY_STARTED")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(contestMapper, never()).updateById(any(ContestEntity.class));
    }

    @Test
    void cancelMarksNotYetStartedContestCancelled() {
        ContestEntity published = contest(205L, ContestStatus.PUBLISHED, futureStart(), futureStart().plusHours(2));
        when(contestMapper.lockById(205L)).thenReturn(205L);
        when(contestMapper.selectById(205L)).thenReturn(published);

        ContestAdminVO result = service.cancel(205L);

        assertThat(result.getStatus()).isEqualTo(ContestStatus.CANCELLED);
        verify(contestMapper).updateById(published);
    }

    @Test
    void detailHidesProblemsFromNonTeacherBeforeStart() {
        CurrentUser student = new CurrentUser(2L, "student", "Student", UserRole.STUDENT);
        when(userService.requireCurrentUser()).thenReturn(student);
        ContestEntity upcoming = contest(206L, ContestStatus.PUBLISHED, futureStart(), futureStart().plusHours(2));
        when(contestMapper.selectById(206L)).thenReturn(upcoming);
        when(contestVisibilityService.problemsHiddenInDetail(any(), anyBoolean(), anyBoolean(), any())).thenReturn(true);

        ContestDetailVO result = service.getDetail(206L);

        assertThat(result.isProblemsHidden()).isTrue();
        assertThat(result.getProblems()).isEmpty();
        verify(contestProblemMapper, never()).selectList(any());
    }

    @Test
    void detailShowsProblemsToTeacherBeforeStart() {
        ContestEntity upcoming = contest(207L, ContestStatus.PUBLISHED, futureStart(), futureStart().plusHours(2));
        when(contestMapper.selectById(207L)).thenReturn(upcoming);
        when(contestProblemMapper.selectList(any()))
                .thenReturn(List.of(contestProblem(207L, 11L, 1, 1)));
        when(problemMapper.selectById(11L)).thenReturn(problem(11L, "p1"));

        ContestDetailVO result = service.getDetail(207L);

        assertThat(result.isProblemsHidden()).isFalse();
        assertThat(result.getProblems()).hasSize(1);
        assertThat(result.getProblems().getFirst().getProblemKey()).isEqualTo("p1");
    }

    /**
     * start_at is inclusive: a contest whose start equals the shared clock is already RUNNING.
     * Reaching for a second LocalDateTime.now() inside the service would make this flaky, so the
     * fixed clock pins the boundary exactly.
     */
    @Test
    void phaseIsRunningAtStartAtBoundary() {
        ContestEntity contest = contest(208L, ContestStatus.PUBLISHED, NOW, NOW.plusHours(2));
        when(contestMapper.selectById(208L)).thenReturn(contest);

        ContestDetailVO result = service.getDetail(208L);

        assertThat(result.getPhase()).isEqualTo(ContestPhase.RUNNING);
    }

    /** end_at is exclusive: at the exact end instant the contest is already ENDED. */
    @Test
    void phaseIsEndedAtEndAtBoundary() {
        ContestEntity contest = contest(209L, ContestStatus.PUBLISHED, NOW.minusHours(2), NOW);
        when(contestMapper.selectById(209L)).thenReturn(contest);

        ContestDetailVO result = service.getDetail(209L);

        assertThat(result.getPhase()).isEqualTo(ContestPhase.ENDED);
    }

    /** A contest starting exactly at the frozen clock has elapsed and can no longer be published. */
    @Test
    void publishRejectsContestStartingAtTheFrozenClock() {
        ContestEntity draft = contest(210L, ContestStatus.DRAFT, NOW, NOW.plusHours(2));
        when(contestMapper.lockById(210L)).thenReturn(210L);
        when(contestMapper.selectById(210L)).thenReturn(draft);
        when(contestProblemMapper.selectList(any()))
                .thenReturn(List.of(contestProblem(210L, 11L, 1, 1)));

        assertThatThrownBy(() -> service.publish(210L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("CONTEST_START_TIME_ELAPSED")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));
    }

    /** A contest starting exactly at the frozen clock has started and can no longer be cancelled. */
    @Test
    void cancelRejectsContestStartingAtTheFrozenClock() {
        ContestEntity published = contest(211L, ContestStatus.PUBLISHED, NOW, NOW.plusHours(2));
        when(contestMapper.lockById(211L)).thenReturn(211L);
        when(contestMapper.selectById(211L)).thenReturn(published);

        assertThatThrownBy(() -> service.cancel(211L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("CONTEST_ALREADY_STARTED")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));
    }

    /** The publish window decision and the updatedAt write must come from the same instant. */
    @Test
    void publishWritesUpdatedAtFromTheSharedClock() {
        ContestEntity draft = contest(212L, ContestStatus.DRAFT, NOW.plusHours(1), NOW.plusHours(3));
        when(contestMapper.lockById(212L)).thenReturn(212L);
        when(contestMapper.selectById(212L)).thenReturn(draft);
        when(contestProblemMapper.selectList(any()))
                .thenReturn(List.of(contestProblem(212L, 11L, 1, 1)));
        when(problemMapper.lockById(11L)).thenReturn(11L);
        when(problemMapper.selectById(11L)).thenReturn(problem(11L, "p1"));

        service.publish(212L);

        assertThat(draft.getUpdatedAt()).isEqualTo(NOW);
    }
    /** A complete and valid draft-update payload; individual tests override the field under test. */
    private SaveContestDTO fullDraftUpdateRequest(ContestEntity contest) {
        SaveContestDTO request = new SaveContestDTO();
        request.setTitle(contest.getTitle());
        request.setDescription(contest.getDescription());
        request.setScoringMode(contest.getScoringMode());
        request.setStartAt(contest.getStartAt());
        request.setEndAt(contest.getEndAt());
        request.setRegistrationStartAt(contest.getRegistrationStartAt());
        request.setRegistrationEndAt(contest.getRegistrationEndAt());
        request.setProblems(List.of());
        return request;
    }

    private void assignContestId(Long id) {
        doAnswer(invocation -> {
            ContestEntity contest = invocation.getArgument(0);
            contest.setId(id);
            return 1;
        }).when(contestMapper).insert(any(ContestEntity.class));
    }

    private SaveContestDTO request(ContestScoringMode mode, ContestProblemInputDTO... problems) {
        LocalDateTime start = futureStart();
        SaveContestDTO request = new SaveContestDTO();
        request.setTitle("周赛");
        request.setDescription("每周一次的竞赛");
        request.setScoringMode(mode.name());
        request.setStartAt(start);
        request.setEndAt(start.plusHours(3));
        request.setRegistrationStartAt(start.minusDays(2));
        request.setRegistrationEndAt(start.minusHours(1));
        request.setProblems(List.of(problems));
        return request;
    }

    private ContestProblemInputDTO problem(String problemKey, Integer score) {
        ContestProblemInputDTO input = new ContestProblemInputDTO();
        input.setProblemKey(problemKey);
        input.setScore(score);
        return input;
    }

    private ContestEntity contest(Long id, ContestStatus status, LocalDateTime startAt, LocalDateTime endAt) {
        ContestEntity contest = new ContestEntity();
        contest.setId(id);
        contest.setTitle("周赛");
        contest.setDescription("每周一次的竞赛");
        contest.setScoringMode(ContestScoringMode.ICPC.name());
        contest.setStatus(status.name());
        contest.setStartAt(startAt);
        contest.setEndAt(endAt);
        contest.setRegistrationStartAt(startAt.minusDays(2));
        contest.setRegistrationEndAt(startAt.minusHours(1));
        contest.setCreatedBy(TEACHER.userId());
        contest.setCreatedAt(NOW.minusDays(1));
        contest.setUpdatedAt(NOW.minusDays(1));
        return contest;
    }

    private ContestProblemEntity contestProblem(Long contestId, Long problemId, int orderIndex, int score) {
        ContestProblemEntity row = new ContestProblemEntity();
        row.setId(contestId * 10 + orderIndex);
        row.setContestId(contestId);
        row.setProblemId(problemId);
        row.setOrderIndex(orderIndex);
        row.setScore(score);
        row.setCreatedAt(NOW);
        row.setUpdatedAt(NOW);
        return row;
    }

    private ProblemEntity problem(Long id, String problemKey) {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(id);
        problem.setProblemKey(problemKey);
        problem.setTitle("题目 " + problemKey);
        problem.setArchived(false);
        problem.setPublicationStatus(ProblemPublicationStatus.PUBLISHED.name());
        return problem;
    }

    private LocalDateTime futureStart() {
        return NOW.plusDays(7);
    }

    private TestCaseEntity hiddenCase() {
        return testCase(false);
    }

    private TestCaseEntity sampleCase() {
        return testCase(true);
    }

    private TestCaseEntity testCase(boolean sample) {
        TestCaseEntity testCase = new TestCaseEntity();
        testCase.setSample(sample);
        return testCase;
    }

    /**
     * After a contest has ENDED the release switch must still be writable: that is the
     * decision a teacher makes once the contest is over. The update path must NOT reject it
     * with END_AT_NOT_EXTENDABLE just because end_at is no longer in the future.
     */
    @Test
    void endedContestStillAllowsTheProblemsPublicReleaseSwitch() {
        ContestEntity ended = contest(220L, ContestStatus.PUBLISHED,
                NOW.minusHours(3), NOW.minusHours(1));
        when(contestMapper.lockById(220L)).thenReturn(220L);
        when(contestMapper.selectById(220L)).thenReturn(ended);
        SaveContestDTO request = new SaveContestDTO();
        request.setProblemsPublic(true);

        ContestAdminVO result = service.update(220L, request);

        assertThat(result.getContestId()).isEqualTo(220L);
        assertThat(ended.getProblemsPublic()).isTrue();
        assertThat(ended.getEndAt()).isEqualTo(NOW.minusHours(1));
        verify(contestMapper).updateById(ended);
        verify(contestMapper, never()).updateMutableFieldsIfEndAtUnchanged(
                anyLong(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    /** A new contest without an explicit switch must persist the default false, not null. */
    @Test
    void createDefaultsProblemsPublicToFalseWhenOmitted() {
        SaveContestDTO request = request(ContestScoringMode.ICPC);
        assignContestId(230L);

        service.create(request);

        ArgumentCaptor<ContestEntity> inserted = ArgumentCaptor.forClass(ContestEntity.class);
        verify(contestMapper).insert(inserted.capture());
        assertThat(inserted.getValue().getProblemsPublic()).isEqualTo(Boolean.FALSE);
    }

    /** Omitting problems_public on a draft update keeps a stored true untouched. */
    @Test
    void draftUpdateKeepsStoredProblemsPublicTrueWhenOmitted() {
        ContestEntity draft = contest(231L, ContestStatus.DRAFT, futureStart(), futureStart().plusHours(2));
        draft.setProblemsPublic(true);
        when(contestMapper.lockById(231L)).thenReturn(231L);
        when(contestMapper.selectById(231L)).thenReturn(draft);
        SaveContestDTO request = fullDraftUpdateRequest(draft);

        service.update(231L, request);

        assertThat(draft.getProblemsPublic()).isTrue();
        verify(contestMapper).updateById(draft);
    }

    /** Omitting problems_public on a draft update keeps a stored false untouched. */
    @Test
    void draftUpdateKeepsStoredProblemsPublicFalseWhenNull() {
        ContestEntity draft = contest(232L, ContestStatus.DRAFT, futureStart(), futureStart().plusHours(2));
        draft.setProblemsPublic(false);
        when(contestMapper.lockById(232L)).thenReturn(232L);
        when(contestMapper.selectById(232L)).thenReturn(draft);
        SaveContestDTO request = fullDraftUpdateRequest(draft);
        request.setProblemsPublic(null);

        service.update(232L, request);

        assertThat(draft.getProblemsPublic()).isFalse();
    }

    /** An explicit boolean on a draft update is written through. */
    @Test
    void draftUpdateWritesExplicitProblemsPublicValue() {
        ContestEntity draft = contest(233L, ContestStatus.DRAFT, futureStart(), futureStart().plusHours(2));
        draft.setProblemsPublic(false);
        when(contestMapper.lockById(233L)).thenReturn(233L);
        when(contestMapper.selectById(233L)).thenReturn(draft);
        SaveContestDTO request = fullDraftUpdateRequest(draft);
        request.setProblemsPublic(true);

        service.update(233L, request);

        assertThat(draft.getProblemsPublic()).isTrue();
    }

    /** Omitting freeze_at on a draft update keeps the stored value: this release has no clear path. */
    @Test
    void draftUpdateKeepsStoredFreezeAtWhenOmitted() {
        LocalDateTime start = futureStart();
        LocalDateTime storedFreezeAt = start.plusMinutes(30);
        ContestEntity draft = contest(234L, ContestStatus.DRAFT, start, start.plusHours(2));
        draft.setFreezeAt(storedFreezeAt);
        when(contestMapper.lockById(234L)).thenReturn(234L);
        when(contestMapper.selectById(234L)).thenReturn(draft);
        SaveContestDTO request = fullDraftUpdateRequest(draft);
        request.setFreezeAt(null);

        service.update(234L, request);

        assertThat(draft.getFreezeAt()).isEqualTo(storedFreezeAt);
    }

    /** An explicit in-range freeze_at on a draft update is validated and written through. */
    @Test
    void draftUpdateWritesExplicitInRangeFreezeAt() {
        LocalDateTime start = futureStart();
        LocalDateTime requestedFreezeAt = start.plusHours(1);
        ContestEntity draft = contest(235L, ContestStatus.DRAFT, start, start.plusHours(2));
        when(contestMapper.lockById(235L)).thenReturn(235L);
        when(contestMapper.selectById(235L)).thenReturn(draft);
        SaveContestDTO request = fullDraftUpdateRequest(draft);
        request.setFreezeAt(requestedFreezeAt);

        service.update(235L, request);

        assertThat(draft.getFreezeAt()).isEqualTo(requestedFreezeAt);
    }

    /**
     * Extending a not-yet-ended contest must go through the CAS statement (not updateById),
     * passing the old and new end_at so the write cannot resurrect an already-ended contest.
     */
    @Test
    void publishedUpdateExtendsEndAtThroughCompareAndSet() {
        LocalDateTime start = futureStart();
        LocalDateTime oldEndAt = start.plusHours(2);
        LocalDateTime newEndAt = start.plusHours(4);
        ContestEntity published = contest(236L, ContestStatus.PUBLISHED, start, oldEndAt);
        when(contestMapper.lockById(236L)).thenReturn(236L);
        when(contestMapper.selectById(236L)).thenReturn(published);
        SaveContestDTO request = new SaveContestDTO();
        request.setEndAt(newEndAt);

        service.update(236L, request);

        org.mockito.Mockito.verify(contestMapper).updateMutableFieldsIfEndAtUnchanged(
                org.mockito.ArgumentMatchers.eq(236L),
                org.mockito.ArgumentMatchers.eq(oldEndAt),
                org.mockito.ArgumentMatchers.eq(newEndAt),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        verify(contestMapper, never()).updateById(any(ContestEntity.class));
    }

    /** Moving end_at earlier is never allowed, even before the contest ends. */
    @Test
    void publishedUpdateRejectsEarlierEndAtWithoutWriting() {
        LocalDateTime start = futureStart();
        ContestEntity published = contest(237L, ContestStatus.PUBLISHED, start, start.plusHours(4));
        when(contestMapper.lockById(237L)).thenReturn(237L);
        when(contestMapper.selectById(237L)).thenReturn(published);
        SaveContestDTO request = new SaveContestDTO();
        request.setEndAt(start.plusHours(2));

        assertThatThrownBy(() -> service.update(237L, request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("END_AT_NOT_EXTENDABLE")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(contestMapper, never()).updateMutableFieldsIfEndAtUnchanged(
                anyLong(), any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(contestMapper, never()).updateById(any(ContestEntity.class));
    }

    /** The CAS returning 0 rows means the contest ended (or another writer won) mid-request. */
    @Test
    void publishedUpdateFailsClosedWhenCompareAndSetMatchesNoRows() {
        LocalDateTime start = futureStart();
        ContestEntity published = contest(238L, ContestStatus.PUBLISHED, start, start.plusHours(2));
        when(contestMapper.lockById(238L)).thenReturn(238L);
        when(contestMapper.selectById(238L)).thenReturn(published);
        when(contestMapper.updateMutableFieldsIfEndAtUnchanged(
                anyLong(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(0);
        SaveContestDTO request = new SaveContestDTO();
        request.setEndAt(start.plusHours(4));

        assertThatThrownBy(() -> service.update(238L, request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("END_AT_NOT_EXTENDABLE")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));
    }

    /** Any teacher manages any contest: created_by is not an ownership check. */
    @Test
    void anyTeacherCanUpdateAndCancelAContestCreatedByAnotherTeacher() {
        LocalDateTime start = futureStart();
        ContestEntity published = contest(239L, ContestStatus.PUBLISHED, start, start.plusHours(2));
        published.setCreatedBy(999L);
        when(contestMapper.lockById(239L)).thenReturn(239L);
        when(contestMapper.selectById(239L)).thenReturn(published);
        SaveContestDTO request = new SaveContestDTO();
        request.setEndAt(start.plusHours(3));

        service.update(239L, request);

        org.mockito.Mockito.verify(contestMapper).updateMutableFieldsIfEndAtUnchanged(
                org.mockito.ArgumentMatchers.eq(239L),
                org.mockito.ArgumentMatchers.eq(start.plusHours(2)),
                org.mockito.ArgumentMatchers.eq(start.plusHours(3)),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());

        ContestEntity cancelTarget = contest(240L, ContestStatus.PUBLISHED, start, start.plusHours(2));
        cancelTarget.setCreatedBy(999L);
        when(contestMapper.lockById(240L)).thenReturn(240L);
        when(contestMapper.selectById(240L)).thenReturn(cancelTarget);

        ContestAdminVO cancelled = service.cancel(240L);

        assertThat(cancelled.getStatus()).isEqualTo(ContestStatus.CANCELLED);
    }
    /** Extending end_at after ENDED must still fail closed. */
    @Test
    void endedContestStillRejectsEndAtExtension() {
        ContestEntity ended = contest(221L, ContestStatus.PUBLISHED,
                NOW.minusHours(3), NOW.minusHours(1));
        when(contestMapper.lockById(221L)).thenReturn(221L);
        when(contestMapper.selectById(221L)).thenReturn(ended);
        SaveContestDTO request = new SaveContestDTO();
        request.setEndAt(NOW.plusHours(2));

        assertThatThrownBy(() -> service.update(221L, request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("END_AT_NOT_EXTENDABLE")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));
    }
}
