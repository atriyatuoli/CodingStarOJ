package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.pojo.dto.CreateSubmissionDTO;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.CaseStatus;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.UserRole;
import com.example.pojo.enums.Verdict;
import com.example.pojo.vo.CaseResultVO;
import com.example.pojo.vo.CreateSubmissionVO;
import com.example.pojo.vo.SubmissionVO;
import com.example.server.auth.CurrentUser;
import com.example.server.mapper.SubmissionCaseMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.JudgeService;
import com.example.server.service.ProblemService;
import com.example.server.service.UserService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Guards the student/teacher visibility rules for judge results. The expected output of a
 * non-sample case is the answer key, so a regression here silently leaks solutions.
 */
class SubmissionServiceImplPermissionTests {
    private static final Long STUDENT_ID = 10L;
    private static final Long OTHER_STUDENT_ID = 11L;
    private static final Long TEACHER_ID = 20L;

    private static final CurrentUser STUDENT = new CurrentUser(STUDENT_ID, "student", "学生", UserRole.STUDENT);
    private static final CurrentUser TEACHER = new CurrentUser(TEACHER_ID, "teacher", "教师", UserRole.TEACHER);

    private SubmissionMapper submissionMapper;
    private SubmissionCaseMapper submissionCaseMapper;
    private ProblemService problemService;
    private UserService userService;
    private ExecutorService judgeExecutor;
    private SubmissionServiceImpl service;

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
        submissionCaseMapper = mock(SubmissionCaseMapper.class);
        problemService = mock(ProblemService.class);
        userService = mock(UserService.class);
        judgeExecutor = mock(ExecutorService.class);
        service = new SubmissionServiceImpl(
                submissionMapper,
                submissionCaseMapper,
                problemService,
                userService,
                mock(JudgeService.class),
                judgeExecutor,
                new JudgeProperties()
        );
        when(submissionCaseMapper.selectList(any())).thenReturn(List.of(
                caseEntity(1, true),
                caseEntity(2, false)
        ));
    }

    @Test
    void studentCannotSubmitADraftProblem() {
        ProblemEntity problem = problem();
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(problemService.getProblemEntity("a-plus-b")).thenReturn(problem);
        doThrow(new BusinessException(409, "Problem is still a draft; verify a reference solution first"))
                .when(problemService).requireActiveReferenceSolution(problem);

        assertThatThrownBy(() -> service.submit(submissionRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(submissionMapper, never()).insert(any(SubmissionEntity.class));
        verify(judgeExecutor, never()).execute(any(Runnable.class));
    }

    @Test
    void teacherCanSubmitADraftProblemForDebugging() {
        ProblemEntity problem = problem();
        when(userService.requireCurrentUser()).thenReturn(TEACHER);
        when(problemService.getProblemEntity("a-plus-b")).thenReturn(problem);
        when(problemService.supports(problem, Language.JAVA21)).thenReturn(true);
        doAnswer(invocation -> {
            SubmissionEntity submission = invocation.getArgument(0);
            submission.setId(99L);
            return 1;
        }).when(submissionMapper).insert(any(SubmissionEntity.class));

        CreateSubmissionVO result = service.submit(submissionRequest());

        assertThat(result.getSubmissionId()).isEqualTo(99L);
        verify(problemService, never()).requireActiveReferenceSolution(problem);
        verify(judgeExecutor).execute(any(Runnable.class));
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

    private SubmissionEntity submission(Long id, Long userId) {
        SubmissionEntity entity = new SubmissionEntity();
        entity.setId(id);
        entity.setUserId(userId);
        entity.setProblemKey("a-plus-b");
        entity.setLanguage(Language.JAVA21.name());
        entity.setStatus(SubmissionStatus.FINISHED.name());
        entity.setVerdict(Verdict.WRONG_ANSWER.name());
        entity.setCreatedAt(LocalDateTime.now());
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
