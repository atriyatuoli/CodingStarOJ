package com.example.contest.service.impl;

import com.example.problem.service.impl.ReferenceSolutionServiceImpl;

import com.example.common.properties.JudgeProperties;
import com.example.pojo.entity.AiTestInputCandidateEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.AiCandidateValidationStatus;
import com.example.pojo.enums.Language;
import com.example.judge.api.SandboxExecutionService;
import com.example.clients.judge.SandboxSlots;
import com.example.problem.mapper.AiTestInputCandidateMapper;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.service.ProblemService;
import com.example.problem.service.ReferenceSolutionService;
import com.example.problem.service.TestCaseIndexAllocator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReferenceSolutionServiceImplTests {
    @Mock
    private ProblemSolutionMapper solutionMapper;
    @Mock
    private ProblemMapper problemMapper;
    @Mock
    private TestCaseMapper testCaseMapper;
    @Mock
    private AiTestInputCandidateMapper candidateMapper;
    @Mock
    private ProblemService problemService;
    @Mock
    private SandboxExecutionService sandbox;
    @Mock
    private TestCaseIndexAllocator testCaseIndexAllocator;
    @Mock private com.example.problem.domain.change.ProblemEvaluationChanges changes;

    private ReferenceSolutionServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ReferenceSolutionServiceImpl(
                solutionMapper,
                problemMapper,
                testCaseMapper,
                candidateMapper,
                problemService,
                sandbox,
                new SandboxSlots(new JudgeProperties()),
                testCaseIndexAllocator, changes
        );
    }

    @Test
    void promoteUsesPersistedExpectedOutputWithoutRunningCodeAgain() {
        ProblemEntity problem = problem();
        AiTestInputCandidateEntity candidate = candidate();
        candidate.setValidationStatus(AiCandidateValidationStatus.READY.name());
        candidate.setExpectedOutput("3\n");
        candidate.setOracleFingerprint(fingerprintFor(referenceSolution(1L, "JAVA21", 3)));
        candidate.setReviewedBy(2L);
        candidate.setReviewedAt(LocalDateTime.now());
        TestCaseEntity existing = new TestCaseEntity();
        existing.setCaseIndex(4);
        when(solutionMapper.selectList(any())).thenReturn(List.of(referenceSolution(1L, "JAVA21", 3)));
        when(problemService.listTestCases(7L)).thenReturn(List.of(existing));
        when(testCaseIndexAllocator.allocate(7L, 1)).thenReturn(List.of(5));
        when(changes.stagePlan(any(),anyString(),any(),
                org.mockito.ArgumentMatchers.<com.example.problem.domain.change.ProblemEvaluationChanges.Request>any())).thenReturn(
                new com.example.pojo.vo.ProblemEvaluationChangeVO("00000000-0000-0000-0000-000000000017",1,
                        "PROMOTE_AI","APPLIED",true,true,true,0,0,0,0,null,null,null));
        when(changes.remember(any(),any())).thenAnswer(call -> call.getArgument(1));

        List<Integer> indexes = service.promote("generation-1", problem, List.of(candidate));

        assertThat(indexes).containsExactly(5);
        verify(testCaseMapper,never()).insert(any(TestCaseEntity.class));
        verify(candidateMapper,never()).updateById(candidate);
        var plan=org.mockito.ArgumentCaptor.forClass(com.example.problem.domain.change.EvaluationChangePlan.class);
        verify(changes).stagePlan(any(),org.mockito.ArgumentMatchers.eq("PROMOTE_AI"),plan.capture(),
                org.mockito.ArgumentMatchers.<com.example.problem.domain.change.ProblemEvaluationChanges.Request>any());
        assertThat(plan.getValue().cases()).extracting(TestCaseEntity::getCaseIndex).containsExactly(4,5);
        assertThat(plan.getValue().cases().getLast().getExpectedOutput()).isEqualTo("3\n");
        verify(sandbox, never()).compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString());
    }

    @Test
    void unknownRemoteExecutionCannotProduceReadyAiCandidates() {
        when(solutionMapper.selectList(any())).thenReturn(List.of(referenceSolution(1L, "JAVA21", 3)));
        org.mockito.Mockito.doAnswer(invocation -> {
            var attempt = invocation.getArgument(0, SandboxExecutionService.ExecutionAttempt.class);
            assertThat(attempt.round()).isNull();
            throw new com.example.clients.judge.ExecutionRequestException(
                    com.example.clients.judge.ExecutionRequestException.Reason.DEADLINE_EXCEEDED,
                    com.example.clients.judge.ExecutionRequestException.RemoteState.UNKNOWN,
                    new SandboxExecutionService.ExecutionCall(attempt, java.util.UUID.randomUUID().toString()));
        }).when(sandbox).compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString());
        var output = service.deriveExpectedOutputs(problem(), List.of(candidate())).getFirst();
        assertThat(output.validationStatus()).isEqualTo(AiCandidateValidationStatus.SOLUTION_FAILED.name());
        assertThat(output.expectedOutput()).isNull();
        assertThat(output.detail()).isEqualTo("Reference solution remote state is unknown");
    }

    @Test
    void activeReferenceSolutionsMustAgreeBeforeCandidateIsReady() {
        when(solutionMapper.selectList(any())).thenReturn(List.of(
                referenceSolution(1L, "JAVA21", 3),
                referenceSolution(2L, "CPP17", 4)
        ));
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(compilation(Language.JAVA21));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(run("3\n"), run("3\n"));

        List<ReferenceSolutionService.ExpectedOutput> outputs = service.deriveExpectedOutputs(
                problem(), List.of(candidate())
        );

        assertThat(outputs).singleElement().satisfies(output -> {
            assertThat(output.expectedOutput()).isEqualTo("3\n");
            assertThat(output.validationStatus()).isEqualTo(AiCandidateValidationStatus.READY.name());
            assertThat(output.solutionAgreement()).isEqualTo("AGREED");
            assertThat(output.oracleFingerprint()).isNotBlank();
        });
        verify(sandbox, org.mockito.Mockito.times(2)).compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString());
    }

    @Test
    void generatesExpectedOutputForAnEmptyInput() {
        when(solutionMapper.selectList(any())).thenReturn(List.of(referenceSolution(1L, "JAVA21", 3)));
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(compilation(Language.JAVA21));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong())).thenReturn(run("constant\n"));

        ReferenceSolutionService.GeneratedExpectedOutput result =
                service.generateExpectedOutput(problem(), "");

        assertThat(result.ready()).isTrue();
        assertThat(result.expectedOutput()).isEqualTo("constant\n");
        assertThat(result.oracleFingerprint()).isNotBlank();
    }

    @Test
    void manualExpectedOutputValidationUsesTheActiveReferenceSolution() {
        when(solutionMapper.selectList(any())).thenReturn(List.of(referenceSolution(1L, "JAVA21", 3)));
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(compilation(Language.JAVA21));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong())).thenReturn(run("3\n"));

        ReferenceSolutionService.ReferenceValidationResult result =
                service.validateExpectedOutput(problem(), "1 2\n", "3\n");

        assertThat(result.valid()).isTrue();
        assertThat(result.oracleFingerprint()).isNotBlank();
    }

    @Test
    void manualExpectedOutputValidationRejectsAReferenceMismatch() {
        when(solutionMapper.selectList(any())).thenReturn(List.of(referenceSolution(1L, "JAVA21", 3)));
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(compilation(Language.JAVA21));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong())).thenReturn(run("3\n"));

        ReferenceSolutionService.ReferenceValidationResult result =
                service.validateExpectedOutput(problem(), "1 2\n", "4\n");

        assertThat(result.valid()).isFalse();
        assertThat(result.status()).isEqualTo("EXPECTED_OUTPUT_MISMATCH");
        assertThat(result.detail()).doesNotContain("4\n");
    }

    @Test
    void disagreedReferenceSolutionsDoNotProduceAnAnswerKey() {
        when(solutionMapper.selectList(any())).thenReturn(List.of(
                referenceSolution(1L, "JAVA21", 3),
                referenceSolution(2L, "CPP17", 4)
        ));
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(compilation(Language.JAVA21));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(run("3\n"), run("4\n"));

        List<ReferenceSolutionService.ExpectedOutput> outputs = service.deriveExpectedOutputs(
                problem(), List.of(candidate())
        );

        assertThat(outputs).singleElement().satisfies(output -> {
            assertThat(output.expectedOutput()).isNull();
            assertThat(output.validationStatus())
                    .isEqualTo(AiCandidateValidationStatus.SOLUTION_DISAGREEMENT.name());
            assertThat(output.solutionAgreement()).isEqualTo("DISAGREED");
        });
    }

    @Test
    void compilationFailureKeepsASpecificFailureReason() {
        when(solutionMapper.selectList(any())).thenReturn(List.of(
                referenceSolution(1L, "JAVA21", 3)
        ));
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(
                new SandboxExecutionService.Compilation(false, null, "syntax error", "Compilation failed")
        );

        List<ReferenceSolutionService.ExpectedOutput> outputs = service.deriveExpectedOutputs(
                problem(), List.of(candidate())
        );

        assertThat(outputs).singleElement().satisfies(output -> {
            assertThat(output.validationStatus())
                    .isEqualTo(AiCandidateValidationStatus.SOLUTION_FAILED.name());
            assertThat(output.detail()).contains("failed to compile");
        });
    }

    private ProblemEntity problem() {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setTimeLimitMs(1000L);
        problem.setMemoryLimitMb(256L);
        return problem;
    }

    private AiTestInputCandidateEntity candidate() {
        AiTestInputCandidateEntity candidate = new AiTestInputCandidateEntity();
        candidate.setId("case_1");
        candidate.setCandidateIndex(1);
        candidate.setInputData("1 2\n");
        candidate.setPromoted(false);
        return candidate;
    }

    private ProblemSolutionEntity referenceSolution(Long id, String language, int version) {
        ProblemSolutionEntity solution = new ProblemSolutionEntity();
        solution.setId(id);
        solution.setProblemId(7L);
        solution.setLanguage(language);
        solution.setSourceCode("source");
        solution.setVersion(version);
        solution.setActive(true);
        return solution;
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

    private String fingerprintFor(ProblemSolutionEntity solution) {
        try {
            String sourceHash = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(solution.getSourceCode().getBytes(java.nio.charset.StandardCharsets.UTF_8))
            );
            String value = solution.getLanguage() + ":" + solution.getVersion() + ":" + sourceHash + "|";
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))
            );
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
