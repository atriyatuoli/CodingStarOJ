package com.example.contest.service.impl;

import com.example.common.web.auth.CurrentUserAccess;

import com.example.submission.service.impl.SubmissionServiceImpl;

import com.example.pojo.entity.ContestRegistrationEntity;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.dto.CreateSubmissionDTO;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.CaseStatus;
import com.example.pojo.enums.ContestStatus;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.UserRole;
import com.example.pojo.enums.Verdict;
import com.example.pojo.vo.CaseResultVO;
import com.example.pojo.vo.CreateSubmissionVO;
import com.example.pojo.vo.SubmissionVO;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.pojo.vo.ProblemFactsVO;
import com.example.common.web.auth.CurrentUser;
import com.example.contest.domain.LocalContestFactsDirectory;
import com.example.contest.mapper.ContestRegistrationMapper;
import com.example.contest.mapper.ContestMapper;
import com.example.contest.mapper.ContestProblemMapper;
import com.example.submission.mapper.SubmissionCaseMapper;
import com.example.submission.mapper.SubmissionMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.submission.service.JudgeService;
import com.example.submission.dispatch.DispatchTestStore;
import com.example.problem.service.ProblemService;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Guards the student/teacher visibility rules for judge results. The expected output of a
 * non-sample case is the answer key, so a regression here silently leaks solutions.
 */
class SubmissionServiceImplPermissionTests {
    private static final ZoneId CONTEST_ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 17, 12, 0);
    private static final Long STUDENT_ID = 10L;
    private static final Long OTHER_STUDENT_ID = 11L;
    private static final Long TEACHER_ID = 20L;

    private static final CurrentUser STUDENT = new CurrentUser(STUDENT_ID, "student", "学生", UserRole.STUDENT);
    private static final CurrentUser TEACHER = new CurrentUser(TEACHER_ID, "teacher", "教师", UserRole.TEACHER);

    private SubmissionMapper submissionMapper;
    private SubmissionCaseMapper submissionCaseMapper;
    private ProblemService problemService;
    private CurrentUserAccess userService;
    private ExecutorService judgeExecutor;
    private ContestMapper contestMapper;
    private ContestProblemMapper contestProblemMapper;
    private ContestRegistrationMapper contestRegistrationMapper;
    private ContestVisibilityService contestVisibilityService;
    private ProblemEvaluationDirectory evaluations;
    private SubmissionServiceImpl service;
    private Clock clock;

    @Test
    void historicalCompletedResultExplicitlyReportsItsMissingEvaluationBasis() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.selectById(1L)).thenReturn(submission(1L, STUDENT_ID));

        var response = new ObjectMapper().valueToTree(service.getSubmission(1L));

        assertThat(response.path("evaluationBasis").asString("")).isEqualTo("LEGACY");
        assertThat(response.path("evaluationVersion").isNull()).isTrue();
        assertThat(response.path("evaluationRound").asLong()).isZero();
        assertThat(response.path("verdict").asString()).isEqualTo("WRONG_ANSWER");
    }

    @Test
    void anAcceptedLibrarySubmissionExposesItsFixedVersionAndInitialRound() {
        ProblemEntity problem = problem();
        problem.setPublicationStatus("PUBLISHED");
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(problemService.getProblemEntity("a-plus-b")).thenReturn(problem);
        when(problemService.supports(problem, Language.JAVA21)).thenReturn(true);
        AtomicReference<SubmissionEntity> stored = new AtomicReference<>();
        when(submissionMapper.insert(any(SubmissionEntity.class))).thenAnswer(invocation -> {
            SubmissionEntity row = invocation.getArgument(0);
            row.setId(50L);
            stored.set(row);
            return 1;
        });
        when(submissionMapper.selectById(50L)).thenAnswer(invocation -> stored.get());

        CreateSubmissionVO accepted = service.submit(submissionRequest());
        SubmissionVO response = service.getSubmission(accepted.getSubmissionId());

        assertThat(response.getEvaluationVersion()).isEqualTo("f".repeat(64));
        assertThat(response.getEvaluationBasis()).isEqualTo("FIXED");
        assertThat(response.getEvaluationRound()).isZero();
        assertThat(response.getScoringPolicy()).isEqualTo("LIBRARY_FAIL_FAST_V1");
    }

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                SubmissionEntity.class
        );
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                SubmissionCaseEntity.class
        );
        submissionMapper = mock(SubmissionMapper.class);
        when(submissionMapper.insert(any(SubmissionEntity.class))).thenAnswer(invocation -> {
            SubmissionEntity row = invocation.getArgument(0);
            row.setId(1L);
            return 1;
        });
        submissionCaseMapper = mock(SubmissionCaseMapper.class);
        problemService = mock(ProblemService.class);
        userService = mock(CurrentUserAccess.class);
        judgeExecutor = mock(ExecutorService.class);
        contestMapper = mock(ContestMapper.class);
        contestProblemMapper = mock(ContestProblemMapper.class);
        contestRegistrationMapper = mock(ContestRegistrationMapper.class);
        contestVisibilityService = mock(ContestVisibilityService.class);
        clock = Clock.fixed(NOW.atZone(CONTEST_ZONE).toInstant(), CONTEST_ZONE);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ContestProblemEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ContestRegistrationEntity.class);
        evaluations = mock(ProblemEvaluationDirectory.class);
        ProblemFactsVO available = new ProblemFactsVO(7L, "a-plus-b", false,
                "PUBLISHED", List.of(Language.JAVA21, Language.CPP17), true);
        when(evaluations.getFacts("a-plus-b")).thenReturn(available);
        when(evaluations.capture("a-plus-b")).thenReturn(evaluation(available));
        service = new SubmissionServiceImpl(submissionMapper, submissionCaseMapper, userService, new JudgeProperties(), new LocalContestFactsDirectory(contestMapper, contestProblemMapper, contestRegistrationMapper, clock), clock, evaluations, DispatchTestStore.fixture(submissionMapper));
        when(submissionCaseMapper.selectList(any())).thenReturn(List.of(
                caseEntity(1, true),
                caseEntity(2, false)
        ));
    }

    @Test
    void studentCannotSubmitWithoutAnActiveReferenceSolution() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(evaluations.getFacts("a-plus-b")).thenReturn(new ProblemFactsVO(7L, "a-plus-b", false,
                "PUBLISHED", List.of(Language.JAVA21), false));

        assertThatThrownBy(() -> service.submit(submissionRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(submissionMapper, never()).insert(any(SubmissionEntity.class));

    }

    @Test
    void teacherCanSubmitADraftProblemForDebugging() {
        when(userService.requireCurrentUser()).thenReturn(TEACHER);
        ProblemFactsVO draft = new ProblemFactsVO(7L, "a-plus-b", false,
                "DRAFT", List.of(Language.JAVA21), false);
        when(evaluations.getFacts("a-plus-b")).thenReturn(draft);
        when(evaluations.capture("a-plus-b")).thenReturn(evaluation(draft));
        doAnswer(invocation -> {
            SubmissionEntity submission = invocation.getArgument(0);
            submission.setId(99L);
            return 1;
        }).when(submissionMapper).insert(any(SubmissionEntity.class));

        CreateSubmissionVO result = service.submit(submissionRequest());

        assertThat(result.getSubmissionId()).isEqualTo(99L);
        verify(problemService, never()).requireActiveReferenceSolution(any());

    }

    @Test
    void studentCannotSubmitADraftProblem() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(evaluations.getFacts("a-plus-b")).thenReturn(new ProblemFactsVO(7L, "a-plus-b", false,
                "DRAFT", List.of(Language.JAVA21), true));

        assertThatThrownBy(() -> service.submit(submissionRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
        verify(evaluations, never()).capture(any());
        verify(submissionMapper, never()).insert(any(SubmissionEntity.class));
    }

    @Test
    void studentCannotSubmitAProblemHiddenByAContest() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(contestProblemMapper.selectHiddenProblemIds(any(),any())).thenReturn(List.of(7L));

        assertThatThrownBy(() -> service.submit(submissionRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
        verify(evaluations, never()).capture(any());
        verify(submissionMapper, never()).insert(any(SubmissionEntity.class));
    }

    @Test
    void aLanguageRemovedBeforeCaptureCannotBeSubmittedUsingStaleFacts() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(evaluations.capture("a-plus-b")).thenReturn(evaluation(new ProblemFactsVO(7L, "a-plus-b", false,
                "PUBLISHED", List.of(Language.CPP17), true)));

        assertThatThrownBy(() -> service.submit(submissionRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
        verify(submissionMapper, never()).insert(any(SubmissionEntity.class));

    }

    private ProblemEvaluationVO evaluation(ProblemFactsVO facts) {
        return new ProblemEvaluationVO("f".repeat(64), NOW, new ProblemEvaluationDataVO(1, facts,
                1000, 256, ProblemEvaluationDataVO.COMPARISON_POLICY, List.of(), List.of()));
    }

    @Test
    void studentSeesSampleOutputButNotHiddenOutput() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.selectById(1L)).thenReturn(submission(1L, STUDENT_ID));

        SubmissionVO result = service.getSubmission(1L);

        CaseResultVO sampleCase = result.getCases().get(0);
        assertThat(sampleCase.isSample()).isTrue();
        assertThat(sampleCase.isOutputHidden()).isFalse();
        assertThat(sampleCase.getExpectedOutput()).isEqualTo("expected-1");
        assertThat(sampleCase.getActualOutput()).isEqualTo("actual-1");

        CaseResultVO hiddenCase = result.getCases().get(1);
        assertThat(hiddenCase.isSample()).isFalse();
        assertThat(hiddenCase.isOutputHidden()).isTrue();
        assertThat(hiddenCase.getExpectedOutput()).isEmpty();
        assertThat(hiddenCase.getActualOutput()).isEmpty();
        // Status and metrics stay visible so the student can still tell which case failed.
        assertThat(hiddenCase.getStatus()).isEqualTo(CaseStatus.WRONG_ANSWER);
        assertThat(hiddenCase.getTimeMs()).isEqualTo(12L);
        assertThat(hiddenCase.getTimeUs()).isEqualTo(11_500L);
        assertThat(hiddenCase.getCpuTimeUs()).isNull();
        assertThat(hiddenCase.getRawMemoryKb()).isNull();
    }

    @Test
    void teacherSeesEveryCaseOutput() {
        when(userService.requireCurrentUser()).thenReturn(TEACHER);
        when(submissionMapper.selectById(1L)).thenReturn(submission(1L, STUDENT_ID));

        SubmissionVO result = service.getSubmission(1L);

        assertThat(result.getCases()).allSatisfy(item -> assertThat(item.isOutputHidden()).isFalse());
        assertThat(result.getCases().get(1).getExpectedOutput()).isEqualTo("expected-2");
        assertThat(result.getCases().get(1).getActualOutput()).isEqualTo("actual-2");
        assertThat(result.getCases().get(1).getCpuTimeUs()).isEqualTo(31_500L);
        assertThat(result.getCases().get(1).getWallTimeUs()).isEqualTo(80_000L);
        assertThat(result.getCases().get(1).getRawMemoryKb()).isEqualTo(50_000L);
        assertThat(result.getCases().get(1).getMemoryBaselineKb()).isEqualTo(47_952L);
    }

    @Test
    void studentCannotReadAnotherStudentsSubmission() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.selectById(2L)).thenReturn(submission(2L, OTHER_STUDENT_ID));

        assertThatThrownBy(() -> service.getSubmission(2L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
    }

    @Test
    void missingSubmissionIsReportedTheSameWayAsAForbiddenOne() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.selectById(999L)).thenReturn(null);

        assertThatThrownBy(() -> service.getSubmission(999L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
    }

    /** A case row written before the sample column existed defaults to hidden, not revealed. */
    @Test
    void nullSampleFlagIsTreatedAsHiddenForStudents() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.selectById(1L)).thenReturn(submission(1L, STUDENT_ID));
        SubmissionCaseEntity legacy = caseEntity(1, false);
        legacy.setSample(null);
        when(submissionCaseMapper.selectList(any())).thenReturn(List.of(legacy));

        CaseResultVO result = service.getSubmission(1L).getCases().get(0);

        assertThat(result.isOutputHidden()).isTrue();
        assertThat(result.getExpectedOutput()).isEmpty();
    }

    @Test
    void studentCannotSubmitToAContestProblemWithoutRegistering() {
        ProblemEntity problem = problem();
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(problemService.getProblemEntity("a-plus-b")).thenReturn(problem);
        when(contestMapper.selectById(3L)).thenReturn(runningContest());
        when(contestProblemMapper.selectOne(any())).thenReturn(contestProblem());
        when(contestRegistrationMapper.selectCount(any())).thenReturn(0L);

        CreateSubmissionDTO request = submissionRequest();
        request.setContestId(3L);

        assertThatThrownBy(() -> service.submit(request))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(403));
        verify(submissionMapper, never()).insert(any(SubmissionEntity.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = Language.class, names = {"C17", "PYTHON3"})
    void registeredStudentMayUseNewLanguageAfterAnUpgradeDuringAnIoiContest(Language language) {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        ContestEntity contest = runningContest();
        contest.setScoringMode("IOI");
        ContestProblemEntity link = contestProblem();
        link.setScore(75);
        when(contestMapper.selectById(3L)).thenReturn(contest);
        when(contestProblemMapper.selectOne(any())).thenReturn(link);
        when(contestRegistrationMapper.selectCount(any())).thenReturn(1L);

        var request = submissionRequest();
        request.setContestId(3L);
        request.setLanguage(language);
        request.setSourceCode(language == Language.C17 ? "int main(void) { return 0; }" : "print(0)");
        assertThatThrownBy(() -> service.submit(request)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo(400));

        var upgraded = new ProblemFactsVO(7L, "a-plus-b", false, "PUBLISHED",
                List.of(Language.JAVA21, Language.CPP17, request.getLanguage()), true);
        when(evaluations.getFacts("a-plus-b")).thenReturn(upgraded);
        when(evaluations.capture("a-plus-b")).thenReturn(evaluation(upgraded));
        service.submit(request);

        var saved = ArgumentCaptor.forClass(SubmissionEntity.class);
        verify(submissionMapper).insert(saved.capture());
        assertThat(saved.getValue().getLanguage()).isEqualTo(language.name());
        assertThat(saved.getValue().getEvaluationVersion()).isEqualTo("f".repeat(64));
        assertThat(saved.getValue().getEvaluationScoringPolicy()).isEqualTo("CONTEST_IOI_HIDDEN_V1");
        assertThat(saved.getValue().getEvaluationProblemScore()).isEqualTo(75);
        assertThat(saved.getValue().getTestSubmission()).isFalse();
    }

    @Test
    void registeredStudentMaySubmitToARunningContestProblem() {
        ProblemEntity problem = problem();
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(problemService.getProblemEntity("a-plus-b")).thenReturn(problem);
        when(contestMapper.selectById(3L)).thenReturn(runningContest());
        when(contestProblemMapper.selectOne(any())).thenReturn(contestProblem());
        when(contestRegistrationMapper.selectCount(any())).thenReturn(1L);
        when(problemService.supports(problem, Language.JAVA21)).thenReturn(true);
        when(submissionMapper.selectCount(any())).thenReturn(0L);

        CreateSubmissionDTO request = submissionRequest();
        request.setContestId(3L);
        service.submit(request);

        ArgumentCaptor<SubmissionEntity> captor = ArgumentCaptor.forClass(SubmissionEntity.class);
        verify(submissionMapper).insert(captor.capture());
        assertThat(captor.getValue().getContestId()).isEqualTo(3L);
        // A registered contestant must not be blocked by the library visibility gate.
        verify(contestVisibilityService, never()).requireVisibleToStudent(any());
    }

    @Test
    void contestSubmissionBeforeTheStartIsRejected() {
        ProblemEntity problem = problem();
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(problemService.getProblemEntity("a-plus-b")).thenReturn(problem);
        ContestEntity upcoming = runningContest();
        upcoming.setStartAt(NOW.plusHours(1));
        when(contestMapper.selectById(3L)).thenReturn(upcoming);

        CreateSubmissionDTO request = submissionRequest();
        request.setContestId(3L);

        assertThatThrownBy(() -> service.submit(request))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));
    }

    @Test
    void contestSubmissionForAProblemOutsideTheContestIsNotFound() {
        ProblemEntity problem = problem();
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(problemService.getProblemEntity("a-plus-b")).thenReturn(problem);
        when(contestMapper.selectById(3L)).thenReturn(runningContest());
        when(contestProblemMapper.selectOne(any())).thenReturn(null);

        CreateSubmissionDTO request = submissionRequest();
        request.setContestId(3L);

        assertThatThrownBy(() -> service.submit(request))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
    }

    /**
     * Contest admission and the persisted createdAt must be the same instant. start_at is
     * inclusive, so a submission at exactly start_at is accepted and stamped with that instant.
     */
    @Test
    void contestSubmissionAtStartAtBoundaryIsAcceptedWithTheSharedInstant() {
        ProblemEntity problem = problem();
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(problemService.getProblemEntity("a-plus-b")).thenReturn(problem);
        ContestEntity atStart = runningContest();
        atStart.setStartAt(NOW);
        atStart.setEndAt(NOW.plusHours(1));
        when(contestMapper.selectById(3L)).thenReturn(atStart);
        when(contestProblemMapper.selectOne(any())).thenReturn(contestProblem());
        when(contestRegistrationMapper.selectCount(any())).thenReturn(1L);
        when(problemService.supports(problem, Language.JAVA21)).thenReturn(true);
        when(submissionMapper.selectCount(any())).thenReturn(0L);

        CreateSubmissionDTO request = submissionRequest();
        request.setContestId(3L);
        service.submit(request);

        ArgumentCaptor<SubmissionEntity> captor = ArgumentCaptor.forClass(SubmissionEntity.class);
        verify(submissionMapper).insert(captor.capture());
        assertThat(captor.getValue().getCreatedAt()).isEqualTo(NOW);
    }

    /** end_at is exclusive: a submission at exactly end_at is rejected before any row is written. */
    @Test
    void contestSubmissionAtEndAtBoundaryIsRejected() {
        ProblemEntity problem = problem();
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(problemService.getProblemEntity("a-plus-b")).thenReturn(problem);
        ContestEntity atEnd = runningContest();
        atEnd.setStartAt(NOW.minusHours(1));
        atEnd.setEndAt(NOW);
        when(contestMapper.selectById(3L)).thenReturn(atEnd);

        CreateSubmissionDTO request = submissionRequest();
        request.setContestId(3L);

        assertThatThrownBy(() -> service.submit(request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("CONTEST_ENDED")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));
        verify(submissionMapper, never()).insert(any(SubmissionEntity.class));
    }

    /** Library submissions use the same injected clock for their createdAt stamp. */
    @Test
    void librarySubmissionUsesTheInjectedClock() {
        ProblemEntity problem = problem();
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(problemService.getProblemEntity("a-plus-b")).thenReturn(problem);
        when(problemService.supports(problem, Language.JAVA21)).thenReturn(true);
        when(submissionMapper.selectCount(any())).thenReturn(0L);

        service.submit(submissionRequest());

        ArgumentCaptor<SubmissionEntity> captor = ArgumentCaptor.forClass(SubmissionEntity.class);
        verify(submissionMapper).insert(captor.capture());
        assertThat(captor.getValue().getContestId()).isNull();
        assertThat(captor.getValue().getCreatedAt()).isEqualTo(NOW);
    }
    private ContestEntity runningContest() {
        ContestEntity contest = new ContestEntity();
        contest.setId(3L);
        contest.setStatus(ContestStatus.PUBLISHED.name());
        contest.setScoringMode("ICPC");
        contest.setStartAt(NOW.minusHours(1));
        contest.setEndAt(NOW.plusHours(1));
        return contest;
    }

    private ContestProblemEntity contestProblem() {
        ContestProblemEntity link = new ContestProblemEntity();
        link.setContestId(3L);
        link.setProblemId(7L);
        return link;
    }

    private CreateSubmissionDTO submissionRequest() {

        CreateSubmissionDTO request = new CreateSubmissionDTO();
        request.setProblemId("a-plus-b");
        request.setLanguage(Language.JAVA21);
        request.setSourceCode("class Main {}");
        return request;
    }

    private ProblemEntity problem() {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setSupportedLanguages("JAVA21,CPP17");
        problem.setArchived(false);
        return problem;
    }

    @Test
    void recentSubmissionsBatchCasesAndPreserveStudentRedaction() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.selectList(any())).thenReturn(List.of(
                submission(2L, STUDENT.userId()), submission(1L, STUDENT.userId())));
        var hidden = caseEntity(1, false);
        hidden.setSubmissionId(1L);
        var sample = caseEntity(1, true);
        sample.setSubmissionId(2L);
        when(submissionCaseMapper.selectList(any())).thenReturn(List.of(hidden, sample));

        var recent = service.listRecent();

        verify(submissionCaseMapper).selectList(any());
        assertThat(recent.get(0).getCases()).singleElement().satisfies(row ->
                assertThat(row.getExpectedOutput()).isEqualTo("expected-1"));
        assertThat(recent.get(1).getCases()).singleElement().satisfies(row ->
                assertThat(row.getExpectedOutput()).isEmpty());
    }

    private SubmissionEntity submission(Long id, Long userId) {
        SubmissionEntity entity = new SubmissionEntity();
        entity.setId(id);
        entity.setUserId(userId);
        entity.setProblemKey("a-plus-b");
        entity.setLanguage(Language.JAVA21.name());
        entity.setStatus(SubmissionStatus.FINISHED.name());
        entity.setVerdict(Verdict.WRONG_ANSWER.name());
        entity.setCreatedAt(NOW);
        return entity;
    }

    private SubmissionCaseEntity caseEntity(int index, boolean sample) {
        SubmissionCaseEntity entity = new SubmissionCaseEntity();
        entity.setCaseIndex(index);
        entity.setStatus(sample ? CaseStatus.ACCEPTED.name() : CaseStatus.WRONG_ANSWER.name());
        entity.setTimeMs(12L);
        entity.setTimeUs(11_500L);
        entity.setCpuTimeUs(31_500L);
        entity.setWallTimeUs(80_000L);
        entity.setMemoryKb(2048L);
        entity.setRawMemoryKb(50_000L);
        entity.setMemoryBaselineKb(47_952L);
        entity.setMetricsVersion("runtime-baseline-v1-java21");
        entity.setExpectedOutput("expected-" + index);
        entity.setActualOutput("actual-" + index);
        entity.setSample(sample);
        return entity;
    }
}
