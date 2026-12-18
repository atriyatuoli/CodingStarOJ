package com.example.contest.service.impl;

import com.example.submission.service.impl.JudgeServiceImpl;

import com.example.common.contest.ContestFactsDirectory;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemFactsVO;
import com.example.clients.judge.SandboxSlots;
import com.example.submission.mapper.SubmissionCaseMapper;
import com.example.submission.mapper.SubmissionMapper;
import com.example.problem.service.ProblemService;
import com.example.submission.dispatch.JudgeAttempt;
import com.example.submission.dispatch.JudgeExecutionTestFixture;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import com.example.pojo.vo.ExecutionLimits;
import java.util.Map;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JudgeServiceImplFixedEvaluationTests {
    private String oldDir;
    @org.junit.jupiter.api.BeforeEach
    void isolate(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        oldDir = System.setProperty("codingstar.case.dir", dir.toString());
    }

    @org.junit.jupiter.api.AfterEach
    void restore() {
        if (oldDir == null) System.clearProperty("codingstar.case.dir");
        else System.setProperty("codingstar.case.dir", oldDir);
    }

    @ParameterizedTest
    @CsvSource({"CPP17,1,1000,256", "PYTHON3,2,1700,384", "PYTHON3,3,1700,384"})
    void queuedVersionKeepsEarlierCasesAndLimitsAfterProblemMutation(Language language, int schemaVersion,
                                                                    long expectedTime, long expectedMemory) {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SubmissionEntity.class);
        SubmissionMapper submissions = mock(SubmissionMapper.class);
        SubmissionCaseMapper results = mock(SubmissionCaseMapper.class);
        ProblemService currentProblems = mock(ProblemService.class);
        SandboxExecutionService sandbox = mock(SandboxExecutionService.class);
        SandboxSlots slots = mock(SandboxSlots.class);
        ProblemEvaluationDirectory evaluations = mock(ProblemEvaluationDirectory.class);
        SubmissionEntity queued = new SubmissionEntity();
        queued.setId(1L);
        queued.setProblemId(7L);
        queued.setProblemKey("a-plus-b");
        queued.setLanguage(language.name());
        queued.setSourceCode("int main() {}");
        queued.setStatus("QUEUED");
        queued.setRejudgeRound(0L);
        queued.setEvaluationVersion("f".repeat(64));
        queued.setEvaluationScoringPolicy("LIBRARY_FAIL_FAST_V1");
        when(submissions.selectById(1L)).thenReturn(queued);
        when(submissions.update(any())).thenReturn(1);
        doAnswer(invocation -> { ((Runnable) invocation.getArgument(0)).run(); return null; })
                .when(slots).run(any(Runnable.class));

        ProblemEntity changed = new ProblemEntity();
        changed.setId(7L);
        changed.setTimeLimitMs(2000L);
        changed.setMemoryLimitMb(512L);
        when(currentProblems.getProblemEntityIncludingArchived("a-plus-b")).thenReturn(changed);
        TestCaseEntity latestCase = new TestCaseEntity();
        latestCase.setCaseIndex(1);
        latestCase.setInputData("10 20\n");
        latestCase.setExpectedOutput("30\n");
        latestCase.setSample(true);
        when(currentProblems.listTestCases(7L)).thenReturn(List.of(latestCase));
        String input = schemaVersion == 3 ? "1 2\n".repeat(20000) : "1 2\n";
        String output = schemaVersion == 3 ? "3\n".repeat(40000) : "3\n";
        when(evaluations.getEvaluation("f".repeat(64))).thenReturn(new ProblemEvaluationVO("f".repeat(64),
                LocalDateTime.of(2026, 10, 21, 12, 0), new ProblemEvaluationDataVO(schemaVersion,
                new ProblemFactsVO(7L, "a-plus-b", false, "PUBLISHED", List.of(language), true),
                1000, 256, ProblemEvaluationDataVO.COMPARISON_POLICY, List.of(),
                List.of(new ProblemEvaluationDataVO.Case(1,
                        com.example.common.judge.CaseFiles.store(input, 100000),
                        com.example.common.judge.CaseFiles.store(output, 100000), schemaVersion != 3)),
                schemaVersion == 1 ? null : Map.of(language, new ExecutionLimits(1700, 384),
                        Language.CPP17, new ExecutionLimits(1000, 256)))));
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(new SandboxExecutionService.Compilation(
                true, new SandboxExecutionService.CompiledProgram(language, new byte[]{1}, "/"), "", ""));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong())).thenAnswer(invocation ->
                new SandboxExecutionService.RunResult(false, false, false, 0, 0, 1, 512,
                        input.equals(invocation.getArgument(2)) ? output + "\r\n" : "0\n", "", true,
                        1000, 1000, 2000, 512, 0, "runtime-baseline-v1-cpp17"));

        JudgeServiceImpl service = new JudgeServiceImpl(submissions, results, sandbox, slots, mock(ContestFactsDirectory.class), evaluations, JudgeExecutionTestFixture.allow(results));
        service.judge(new JudgeAttempt("test-task", 1L, 0L, "test", 1L));

        ArgumentCaptor<List<SubmissionCaseEntity>> saved = ArgumentCaptor.captor();
        verify(results).insertCases(saved.capture());
        assertThat(saved.getValue().getFirst().getStatus()).isEqualTo("ACCEPTED");
        if (schemaVersion == 3) assertThat(saved.getValue().getFirst().getExpectedOutput()).startsWith("3\n").endsWith("（输出已截断）");
        else assertThat(saved.getValue().getFirst().getExpectedOutput()).isEqualTo("3\n");
        verify(sandbox).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), eq(input), eq(expectedTime), eq(expectedMemory));
    }
}
