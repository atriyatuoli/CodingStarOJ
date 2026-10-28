package com.example.contest.service.impl;

import com.example.problem.service.impl.DiscriminationScoringServiceImpl;

import com.example.common.exception.BusinessException;
import com.example.common.properties.AiGenerationProperties;
import com.example.common.properties.JudgeProperties;
import com.example.common.submission.SubmissionFactsDirectory;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.entity.AiTestInputCandidateEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.submission.SubmissionFacts;
import com.example.clients.judge.SandboxSlots;
import com.example.problem.mapper.AiTestInputCandidateMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DiscriminationScoringServiceImplTests {
    @Test
    void limitedWrongSourcesAreDeduplicatedBeforeScoringCandidates() {
        var facts = mock(SubmissionFactsDirectory.class);
        when(facts.wrongSamples(7L, 10)).thenReturn(List.of(
                new SubmissionFacts.WrongSample(1L, 7L, "CPP17", "wrong-source"),
                new SubmissionFacts.WrongSample(2L, 7L, "CPP17", "wrong-source")));
        var sandbox = mock(SandboxExecutionService.class);
        var program = new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/work/program");
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), eq(Language.CPP17), eq("wrong-source")))
                .thenReturn(new SandboxExecutionService.Compilation(true, program, "", ""));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), eq(program), anyString(), anyLong(), anyLong()))
                .thenReturn(new SandboxExecutionService.RunResult(false, false, false, 0, 0, 1, 1, "wrong", "", true));
        var candidate = candidate();
        var service = new DiscriminationScoringServiceImpl(facts, mock(AiTestInputCandidateMapper.class), sandbox,
                new SandboxSlots(new JudgeProperties()), new AiGenerationProperties());
        service.score(problem(), List.of(candidate));
        assertThat(candidate.getDiscriminationScore()).isEqualTo(1);
        verify(sandbox, times(1)).compile(any(SandboxExecutionService.ExecutionAttempt.class), eq(Language.CPP17), eq("wrong-source"));
    }

    @Test
    void unavailableWrongSamplesNeverBecomeSuccessfulZeroSampleScores() {
        var facts = mock(SubmissionFactsDirectory.class);
        when(facts.wrongSamples(7L, 10)).thenThrow(new BusinessException(503, "SUBMISSION_FACTS_UNAVAILABLE"));
        var candidate = candidate();
        var service = new DiscriminationScoringServiceImpl(facts, mock(AiTestInputCandidateMapper.class),
                mock(SandboxExecutionService.class), new SandboxSlots(new JudgeProperties()), new AiGenerationProperties());
        assertThatThrownBy(() -> service.score(problem(), List.of(candidate)))
                .isInstanceOf(BusinessException.class).hasMessage("SUBMISSION_FACTS_UNAVAILABLE");
        assertThat(candidate.getDiscriminationScore()).isNull();
    }

    private ProblemEntity problem() {
        var problem = new ProblemEntity();
        problem.setId(7L); problem.setTimeLimitMs(1000L); problem.setMemoryLimitMb(256L);
        return problem;
    }

    private AiTestInputCandidateEntity candidate() {
        var candidate = new AiTestInputCandidateEntity();
        candidate.setId("candidate-1"); candidate.setGenerationId("generation-1");
        candidate.setInputData("1 2"); candidate.setExpectedOutput("3");
        return candidate;
    }
}
