package com.example.problem.ai;

import com.example.common.exception.BusinessException;
import com.example.common.judge.CaseFiles;
import com.example.common.judge.OutputComparator;
import com.example.common.judge.TestCaseInputNormalizer;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.enums.Language;
import com.example.pojo.vo.ExecutionLimits;
import com.example.problem.ai.task.QualityChecks;
import com.example.problem.ai.task.QualityChecks.Step;
import com.example.problem.ai.AiProblemGenerationAgentClient.GeneratedPackage;
import com.example.problem.ai.AiProblemGenerationAgentClient.GeneratedSample;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/** Produce public outputs from trusted sandbox executions, never from model predictions. */
public final class DraftSamples {
    private DraftSamples() {}

    public enum Failure { DRAFT_SAMPLE_CONFLICT, DRAFT_SAMPLE_COMPILE, DRAFT_SAMPLE_EXECUTION, DRAFT_SAMPLE_OUTPUT }

    public static final class Rejected extends BusinessException {
        public Rejected(Failure reason) { super(422, reason.name()); }
    }

    public static GeneratedPackage verify(GeneratedPackage draft, SandboxExecutionService sandbox,
            String taskId, long fence, Runnable assertLease, Runnable onCrossCheck, QualityChecks checks) {
        List<GeneratedSample> samples = draft.samples();
        var comparator = new OutputComparator();
        var answers = new String[samples.size()];
        for (String role : List.of("PRIMARY", "INDEPENDENT")) {
            boolean independent = role.equals("INDEPENDENT");
            if (independent) onCrossCheck.run();
            int checked = 0;
            for (var solution : draft.solutions()) {
                if (!role.equals(solution.role())) continue;
                assertLease.run();
                var language = Language.valueOf(solution.language());
                var attempt = new SandboxExecutionService.ExecutionAttempt("draft-" + taskId, null,
                        fence + "-" + role + "-" + language);
                checks.start(independent ? Step.DRAFT_ALT_BUILD : Step.DRAFT_STD_BUILD, 1);
                var compiled = sandbox.compile(attempt, language, solution.sourceCode());
                if (!compiled.success() || compiled.program() == null)
                    throw new Rejected(Failure.DRAFT_SAMPLE_COMPILE);
                checks.advance();
                checks.finish();
                var limits = ExecutionLimits.forLanguage(language, draft.problem().path("timeLimitMs").asLong(),
                        draft.problem().path("memoryLimitMb").asLong());
                checks.start(independent ? Step.DRAFT_ALT_RUN : Step.DRAFT_STD_RUN, samples.size());
                for (int i = 0; i < samples.size(); i++) {
                    assertLease.run();
                    var sample = samples.get(i);
                    var run = sandbox.run(attempt, compiled.program(), sample.inputData(),
                            limits.timeLimitMs(), limits.memoryLimitMb());
                    if (!run.trustedMetrics() || run.timedOut() || run.memoryExceeded() || run.outputExceeded()
                            || run.exitCode() != 0) throw new Rejected(Failure.DRAFT_SAMPLE_EXECUTION);
                    String output = run.stdout();
                    if (output == null || output.isBlank() || output.indexOf(0) >= 0
                            || TestCaseInputNormalizer.utf8Length(output) > CaseFiles.SAMPLE)
                        throw new Rejected(Failure.DRAFT_SAMPLE_OUTPUT);
                    if (answers[i] == null) {
                        answers[i] = output;
                    } else if (!comparator.matches(output, answers[i])) {
                        throw new Rejected(Failure.DRAFT_SAMPLE_CONFLICT);
                    }
                    checks.advance();
                }
                checks.finish();
                checked++;
            }
            if (checked == 0) throw new Rejected(Failure.DRAFT_SAMPLE_EXECUTION);
        }
        // Only a fully checked package can be hashed and sent for approval.
        ObjectNode problem = (ObjectNode) draft.problem().deepCopy();
        var computed = new ArrayList<GeneratedSample>();
        for (int index = 0; index < samples.size(); index++) {
            computed.add(new GeneratedSample(samples.get(index).inputData(), answers[index]));
            ((ObjectNode) problem.path("samples").get(index)).put("outputData", answers[index]);
            if (index == 0) problem.put("sampleOutput", answers[index]);
        }
        return new GeneratedPackage(problem, List.copyOf(computed), draft.inputSpec(), draft.solutionPlan(),
                draft.correctnessEvidence(), draft.validator(), draft.solutions(), draft.testCases(),
                draft.review(), draft.meta(), null);
    }
}
