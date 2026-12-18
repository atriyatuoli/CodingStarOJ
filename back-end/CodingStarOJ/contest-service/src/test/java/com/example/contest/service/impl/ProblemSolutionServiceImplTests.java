package com.example.contest.service.impl;

import com.example.problem.service.impl.ProblemSolutionServiceImpl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.pojo.dto.SaveProblemSolutionDTO;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.vo.ProblemSolutionVO;
import com.example.judge.api.SandboxExecutionService;
import com.example.clients.judge.SandboxSlots;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProblemSolutionServiceImplTests {
    @Mock
    private ProblemSolutionMapper solutionMapper;
    @Mock
    private ProblemMapper problemMapper;
    @Mock
    private TestCaseMapper testCaseMapper;
    @Mock
    private ProblemService problemService;
    @Mock
    private SandboxExecutionService sandbox;
    @Mock
    private TransactionTemplate transactions;
    @Mock
    private ContestVisibilityService contestVisibilityService;
    @Mock private com.example.problem.domain.change.ProblemEvaluationChanges changes;

    private ProblemSolutionServiceImpl service;
    private ProblemEntity problem;
    private TestCaseEntity sample;
    private TestCaseEntity hidden;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ProblemSolutionEntity.class
        );
        JudgeProperties properties = new JudgeProperties();
        service = new ProblemSolutionServiceImpl(
                solutionMapper, problemMapper, testCaseMapper, problemService, sandbox,
                new SandboxSlots(properties), properties, transactions, contestVisibilityService, changes
        );
        problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setTimeLimitMs(1000L);
        problem.setMemoryLimitMb(256L);
        problem.setSampleInput("");
        problem.setSampleOutput("3\n");
        problem.setSupportedLanguages("JAVA21,CPP17");

        sample = testCase(1, true, "", "3\n");
        hidden = testCase(2, false, "4 5\n", "9\n");
        when(problemService.getProblemEntity("a-plus-b")).thenReturn(problem);
        when(problemService.supports(eq(problem), any())).thenAnswer(call ->
                List.of(problem.getSupportedLanguages().split(",")).contains(((Language) call.getArgument(1)).name()));
        when(problemService.listTestCases(7L)).thenReturn(List.of(sample, hidden));

        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenAnswer(call -> compilation(call.getArgument(1)));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"JAVA21,1000,256", "PYTHON3,2000,512"})
    void firstReferenceSolutionChecksEverySampleAndKeepsAuthoredExpectedOutputs(
            Language language, long timeMs, long memoryMb) {
        problem.setSupportedLanguages("JAVA21,PYTHON3");
        TestCaseEntity sample2 = testCase(3, true, "2 3\n", "5\n");
        TestCaseEntity hidden2 = testCase(4, false, "10 20\n", "30\n");
        useCases(sample, sample2, hidden, hidden2);
        stubSuccessfulPersistence();
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(run("3\n"), run("5\n"), run("9\n"), run("30\n"));

        var request = request();
        request.setLanguage(language);
        ProblemSolutionVO result = service.save("a-plus-b", request);

        assertThat(result.getActive()).isTrue();
        assertThat(sample.getExpectedOutput()).isEqualTo("3\n");
        assertThat(sample2.getExpectedOutput()).isEqualTo("5\n");
        assertThat(hidden.getExpectedOutput()).isEqualTo("9\n");
        assertThat(hidden2.getExpectedOutput()).isEqualTo("30\n");

        InOrder runs = inOrder(sandbox);
        runs.verify(sandbox).run(
                any(SandboxExecutionService.ExecutionAttempt.class), any(), eq(""), eq(timeMs), eq(memoryMb)
        );
        runs.verify(sandbox).run(
                any(SandboxExecutionService.ExecutionAttempt.class), any(), eq("2 3\n"), eq(timeMs), eq(memoryMb)
        );
        runs.verify(sandbox).run(
                any(SandboxExecutionService.ExecutionAttempt.class), any(), eq("4 5\n"), eq(timeMs), eq(memoryMb)
        );
        runs.verify(sandbox).run(
                any(SandboxExecutionService.ExecutionAttempt.class), any(), eq("10 20\n"), eq(timeMs), eq(memoryMb)
        );
        verify(sandbox, times(4)).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
        verify(testCaseMapper, never()).updateById(sample);
        verify(testCaseMapper, never()).updateById(sample2);
        verify(testCaseMapper,never()).updateById(any(TestCaseEntity.class));
        var plan=org.mockito.ArgumentCaptor.forClass(com.example.problem.domain.change.EvaluationChangePlan.class);
        verify(changes).stagePlan(eq(problem),eq("ACTIVATE_SOLUTION"),plan.capture(),
                org.mockito.ArgumentMatchers.<com.example.problem.domain.change.ProblemEvaluationChanges.Request>any());
        assertThat(plan.getValue().cases()).extracting(TestCaseEntity::getExpectedOutput).containsExactly("3\n","5\n","9\n","30\n");
        verify(solutionMapper).insert(any(ProblemSolutionEntity.class));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "CODINGSTAR_LIVE_JUDGE_TEST", matches = "true")
    void verifiesPythonReferenceThroughTheRealJudge() {
        org.mockito.Mockito.reset(sandbox);
        var connection = new com.example.common.properties.JudgeServiceProperties();
        connection.setBaseUrl(System.getenv().getOrDefault("JUDGE_SERVICE_BASE_URL", connection.getBaseUrl()));
        connection.setToken(System.getenv("JUDGE_SERVICE_TOKEN"));
        var liveJudge = new com.example.clients.judge.JudgeServiceClient(connection,
                tools.jackson.databind.json.JsonMapper.builderWithJackson2Defaults().build());
        liveJudge.requireReady();
        JudgeProperties properties = new JudgeProperties();
        var liveService = new ProblemSolutionServiceImpl(solutionMapper, problemMapper, testCaseMapper, problemService,
                liveJudge, new SandboxSlots(properties), properties, transactions, contestVisibilityService, changes);
        problem.setSupportedLanguages("PYTHON3");
        problem.setSampleInput("1 2\n");
        sample.setInputData("1 2\n");
        stubSuccessfulPersistence();

        var request = request();
        request.setLanguage(Language.PYTHON3);
        request.setSourceCode("print(sum(map(int, input().split())))");
        assertThat(liveService.save("a-plus-b", request).getActive()).isTrue();
        assertThat(sample.getExpectedOutput()).isEqualTo("3\n");
        assertThat(hidden.getExpectedOutput()).isEqualTo("9\n");
    }

    @Test
    void compileFailureFallsBackToStructuredSandboxMessageWhenDiagnosticsAreEmpty() {
        org.mockito.Mockito.reset(sandbox);
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(
                new SandboxExecutionService.Compilation(
                        false,
                        null,
                        "",
                        "Compilation timed out"
                )
        );

        assertThatThrownBy(() -> service.save("a-plus-b", request()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    assertThat(((BusinessException) ex).getCode()).isEqualTo(422);
                    assertThat(ex.getMessage()).contains("Solution failed to compile: Compilation timed out");
                });

        verify(sandbox, never()).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
        verify(solutionMapper, never()).insert(any(ProblemSolutionEntity.class));
    }

    @Test
    void secondSampleOutputMismatchPreventsReferenceSolutionActivation() {
        TestCaseEntity sample2 = testCase(3, true, "2 3\n", "5\n");
        useCases(sample, sample2, hidden);
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(run("3\n"), run("6\n"));

        assertThatThrownBy(() -> service.save("a-plus-b", request()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    assertThat(((BusinessException) ex).getCode()).isEqualTo(422);
                    assertThat(ex.getMessage()).contains("sample #2");
                });

        verify(sandbox, times(2)).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
        verify(sandbox, never()).run(
                any(SandboxExecutionService.ExecutionAttempt.class), any(), eq(hidden.getInputData()), anyLong(), anyLong()
        );
        verify(transactions, never()).execute(any());
        verify(testCaseMapper, never()).updateById(any(TestCaseEntity.class));
        verify(solutionMapper, never()).insert(any(ProblemSolutionEntity.class));
    }

    @Test
    void verifiesAnAuthoredEmptyOutput() {
        hidden.setExpectedOutput("");
        stubSuccessfulPersistence();
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(run("3\n"), run(""));

        service.save("a-plus-b", request());

        assertThat(hidden.getExpectedOutput()).isEmpty();
    }

    @Test
    void replacementReferenceSolutionVerifiesEverySampleAndExistingHiddenAnswer() {
        TestCaseEntity sample2 = testCase(3, true, "2 3\n", "5\n");
        useCases(sample, sample2, hidden);
        stubSuccessfulPersistence();
        hidden.setExpectedOutput("9\n");
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(run("3\n"), run("5\n"), run("9\n"));

        service.save("a-plus-b", request());

        InOrder runs = inOrder(sandbox);
        runs.verify(sandbox).run(
                any(SandboxExecutionService.ExecutionAttempt.class), any(), eq(""), eq(1000L), eq(256L)
        );
        runs.verify(sandbox).run(
                any(SandboxExecutionService.ExecutionAttempt.class), any(), eq("2 3\n"), eq(1000L), eq(256L)
        );
        runs.verify(sandbox).run(
                any(SandboxExecutionService.ExecutionAttempt.class), any(), eq("4 5\n"), eq(1000L), eq(256L)
        );
        verify(sandbox, times(3)).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
        verify(testCaseMapper, never()).updateById(any(TestCaseEntity.class));
        verify(solutionMapper).insert(any(ProblemSolutionEntity.class));
    }

    @Test
    void legacyProblemWithoutSampleRowsFallsBackToLegacySampleFields() {
        hidden.setExpectedOutput("9\n");
        useCases(hidden);
        stubSuccessfulPersistence();
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(run("3\n"), run("9\n"));

        service.save("a-plus-b", request());

        InOrder runs = inOrder(sandbox);
        runs.verify(sandbox).run(
                any(SandboxExecutionService.ExecutionAttempt.class), any(), eq(problem.getSampleInput()),
                eq(1000L), eq(256L)
        );
        runs.verify(sandbox).run(
                any(SandboxExecutionService.ExecutionAttempt.class), any(), eq(hidden.getInputData()),
                eq(1000L), eq(256L)
        );
        verify(sandbox, times(2)).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
        verify(testCaseMapper, never()).updateById(any(TestCaseEntity.class));
    }

    @Test
    void sampleCollectionMustMirrorLegacySampleFields() {
        problem.setSampleInput("1 2\n");
        problem.setSampleOutput("3\n");

        assertThatThrownBy(() -> service.save("a-plus-b", request()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    assertThat(((BusinessException) ex).getCode()).isEqualTo(409);
                    assertThat(ex.getMessage()).contains("sample metadata is inconsistent");
                });

        verify(sandbox, never()).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
        verify(transactions, never()).execute(any());
        verify(solutionMapper, never()).insert(any(ProblemSolutionEntity.class));
    }

    @Test
    void changingSampleFlagInvalidatesTheVerifiedFingerprint() {
        when(problemMapper.lockById(7L)).thenAnswer(invocation -> {
            sample.setSample(false);
            return 7L;
        });
        doAnswer(invocation -> ((TransactionCallback<?>) invocation.getArgument(0)).doInTransaction(null))
                .when(transactions).execute(any());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(run("3\n"), run("9\n"));

        assertThatThrownBy(() -> service.save("a-plus-b", request()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    assertThat(((BusinessException) ex).getCode()).isEqualTo(409);
                    assertThat(ex.getMessage()).contains("changed during solution verification");
                });

        verify(solutionMapper, never()).insert(any(ProblemSolutionEntity.class));
        verify(testCaseMapper, never()).updateById(any(TestCaseEntity.class));
    }

    @Test
    void sampleOutputMismatchPreventsReferenceSolutionActivation() {
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(run("4\n"));

        assertThatThrownBy(() -> service.save("a-plus-b", request()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(422));

        verify(transactions, never()).execute(any());
        verify(solutionMapper, never()).insert(any(ProblemSolutionEntity.class));
    }

    @Test
    void mismatchingReferenceSolutionCannotBeActivated() {
        hidden.setExpectedOutput("9\n");
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(run("3\n"), run("8\n"));

        assertThatThrownBy(() -> service.save("a-plus-b", request()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(422));

        verify(solutionMapper, never()).insert(any(ProblemSolutionEntity.class));
    }

    private void useCases(TestCaseEntity... cases) {
        when(problemService.listTestCases(7L)).thenReturn(List.of(cases));
    }

    private void stubSuccessfulPersistence() {
        stubPersistenceWithMutation(() -> {
        });
    }

    private void stubPersistenceWithMutation(Runnable beforeLock) {
        org.mockito.Mockito.lenient().when(changes.stagePlan(any(),anyString(),any(),
                org.mockito.ArgumentMatchers.<com.example.problem.domain.change.ProblemEvaluationChanges.Request>any())).thenReturn(
                new com.example.pojo.vo.ProblemEvaluationChangeVO("00000000-0000-0000-0000-000000000017",1,
                        "ACTIVATE_SOLUTION","APPLIED",true,true,true,0,0,0,0,null,null,null));
        org.mockito.Mockito.lenient().when(changes.remember(any(),any())).thenAnswer(call -> call.getArgument(1));
        when(problemMapper.lockById(7L)).thenAnswer(invocation -> {
            beforeLock.run();
            return 7L;
        });
        when(solutionMapper.selectList(any())).thenReturn(List.of());
        doAnswer(invocation -> ((TransactionCallback<?>) invocation.getArgument(0)).doInTransaction(null))
                .when(transactions).execute(any());
        doAnswer(invocation -> {
            ProblemSolutionEntity entity = invocation.getArgument(0);
            entity.setId(100L);
            return 1;
        }).when(solutionMapper).insert(any(ProblemSolutionEntity.class));
    }

    private SaveProblemSolutionDTO request() {
        SaveProblemSolutionDTO request = new SaveProblemSolutionDTO();
        request.setLanguage(Language.JAVA21);
        request.setSourceCode("class Main {}");
        return request;
    }

    private TestCaseEntity testCase(int index, boolean isSample, String input, String output) {
        TestCaseEntity entity = new TestCaseEntity();
        entity.setId((long) index);
        entity.setProblemId(7L);
        entity.setCaseIndex(index);
        entity.setInputData(input);
        entity.setExpectedOutput(output);
        entity.setSample(isSample);
        entity.setCreatedAt(LocalDateTime.now());
        return entity;
    }

    private SandboxExecutionService.Compilation compilation(Language language) {
        return new SandboxExecutionService.Compilation(
                true,
                new SandboxExecutionService.CompiledProgram(language, new byte[]{1}, "/work"),
                "",
                ""
        );
    }

    private SandboxExecutionService.RunResult run(String stdout) {
        return new SandboxExecutionService.RunResult(
                false, false, false, 0, 0, 10, 1, stdout, "", true
        );
    }
}
