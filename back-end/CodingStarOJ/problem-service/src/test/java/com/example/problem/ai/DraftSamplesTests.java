package com.example.problem.ai;

import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.enums.Language;
import com.example.problem.ai.task.QualityChecks;
import com.example.problem.ai.task.AiTaskStore;
import com.example.problem.ai.AiProblemGenerationAgentClient.GeneratedPackage;
import com.example.problem.ai.AiProblemGenerationAgentClient.GeneratedSample;
import com.example.problem.ai.AiProblemGenerationAgentClient.GeneratedSolution;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DraftSamplesTests {
    private final AiTaskStore store = mock(AiTaskStore.class);
    private final SandboxExecutionService sandbox = mock(SandboxExecutionService.class);
    private final AtomicInteger rechecks = new AtomicInteger();

    private GeneratedPackage draft() {
        var problem = new ObjectMapper().createObjectNode().put("sampleOutput", "15\n16\n8")
                .put("timeLimitMs", 2000).put("memoryLimitMb", 256);
        var samples = List.of(new GeneratedSample("input1", "15\n16\n8"), new GeneratedSample("input2", "7"));
        var array = problem.putArray("samples");
        samples.forEach(sample -> array.addObject().put("inputData", sample.inputData()).put("outputData", sample.outputData()));
        var sources = List.of(new GeneratedSolution("CPP17", "PRIMARY", "a", ""),
                new GeneratedSolution("CPP17", "INDEPENDENT", "b", ""));
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString()))
                .thenReturn(new SandboxExecutionService.Compilation(true,
                        new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/work"), "", ""));
        return new GeneratedPackage(problem, samples, null, null, List.of(), null, sources, List.of(), null, null);
    }

    private SandboxExecutionService.RunResult output(String text) {
        return new SandboxExecutionService.RunResult(false,false,false,0,0,1,1,text,"",true);
    }

    private GeneratedPackage verifyDraft(GeneratedPackage draft) {
        try (var checks = new QualityChecks(store, null, 1)) {
            return DraftSamples.verify(draft, sandbox, "task", 1, () -> {}, rechecks::incrementAndGet, checks);
        }
    }

    @Test void recordsSampleProgressAndStopsAtFirstDisagreement() {
        var draft = draft();
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(output("7"), output("8"), output("7"), output("9"));
        assertThatThrownBy(() -> verifyDraft(draft)).hasMessage("DRAFT_SAMPLE_CONFLICT");
        var events = org.mockito.ArgumentCaptor.forClass(ProblemStage.class);
        verify(store, atLeastOnce()).recordQuality(isNull(), events.capture());
        assertThat(events.getAllValues()).extracting(e -> e.stage()+":"+e.status()+":"+e.quality().completed())
                .containsExactly("DRAFT_STD_BUILD:STARTED:0", "DRAFT_STD_BUILD:COMPLETED:1",
                        "DRAFT_STD_RUN:STARTED:0", "DRAFT_STD_RUN:PROGRESS:1", "DRAFT_STD_RUN:COMPLETED:2",
                        "DRAFT_ALT_BUILD:STARTED:0", "DRAFT_ALT_BUILD:COMPLETED:1",
                        "DRAFT_ALT_RUN:STARTED:0", "DRAFT_ALT_RUN:PROGRESS:1", "DRAFT_ALT_RUN:FAILED:1");
    }

    @Test void sandboxDiscardsPredictionsAndChecksEveryExample() {
        var draft = draft();
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(output("15\n16\n7"), output("7\n"), output("15\n16\n7\n"), output("7"));
        var result = verifyDraft(draft);
        assertThat(result.problem().path("sampleOutput").asText()).isEqualTo("15\n16\n7");
        assertThat(result.problem().at("/samples/0/outputData").asText()).isEqualTo(result.samples().getFirst().outputData());
        assertThat(draft.problem().path("sampleOutput").asText()).endsWith("8");
        assertThat(result.samples().getLast().outputData()).isEqualTo("7\n");
        assertThat(rechecks.get()).isOne();
        verify(sandbox, times(2)).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), eq("input2"), anyLong(), anyLong());
    }

    @Test void conflictingProgramsNeverOverwriteTheSample() {
        var draft = draft();
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(output("15\n16\n7"), output("7"), output("15\n16\n8"));
        assertThatThrownBy(() -> verifyDraft(draft)).hasMessage("DRAFT_SAMPLE_CONFLICT");
        assertThat(draft.problem().path("sampleOutput").asText()).endsWith("8");
    }

    @Test void untrustedResultCannotBecomeAProposedOutput() {
        var draft = draft();
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(new SandboxExecutionService.RunResult(false,false,false,0,0,1,1,"7","",false));
        assertThatThrownBy(() -> verifyDraft(draft)).hasMessage("DRAFT_SAMPLE_EXECUTION");
        assertThat(rechecks.get()).isZero();
    }

    @Test void agreementWithPredictionCannotBypassIndependentCheck() {
        var draft = draft();
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(output("15\n16\n8\n"), output("7"), output("15\n16\n7\n"));
        assertThatThrownBy(() -> verifyDraft(draft)).hasMessage("DRAFT_SAMPLE_CONFLICT");
        verify(sandbox, times(2)).compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString());
    }
}
