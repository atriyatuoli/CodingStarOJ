package com.example.problem.service.impl;

import com.example.common.submission.SubmissionFactsDirectory;
import com.example.common.judge.OutputComparator;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.entity.AiTestInputCandidateEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.submission.SubmissionFacts.WrongSample;
import com.example.pojo.enums.Language;
import com.example.pojo.vo.ExecutionLimits;
import com.example.judge.api.SandboxExecutionService;
import com.example.clients.judge.SandboxSlots;
import com.example.problem.mapper.AiTestInputCandidateMapper;
import com.example.problem.service.DiscriminationScoringService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class DiscriminationScoringServiceImpl implements DiscriminationScoringService {
    private static final Logger log = LoggerFactory.getLogger(DiscriminationScoringServiceImpl.class);

    private final SubmissionFactsDirectory submissions;
    private final AiTestInputCandidateMapper candidateMapper;
    private final SandboxExecutionService sandbox;
    private final SandboxSlots slots;
    private final AiGenerationProperties properties;
    private final OutputComparator comparator = new OutputComparator();

    public DiscriminationScoringServiceImpl(
            SubmissionFactsDirectory submissions,
            AiTestInputCandidateMapper candidateMapper,
            SandboxExecutionService sandbox,
            SandboxSlots slots,
            AiGenerationProperties properties
    ) {
        this.submissions = submissions;
        this.candidateMapper = candidateMapper;
        this.sandbox = sandbox;
        this.slots = slots;
        this.properties = properties;
    }

    @Override
    public void score(ProblemEntity problem, List<AiTestInputCandidateEntity> candidates) {
        if (candidates.isEmpty()) return;

        Map<String, Integer> scores = new HashMap<>();
        String generationId = candidates.getFirst().getGenerationId();
        var attempt = SandboxExecutionService.ExecutionAttempt.verification(
                "score-" + (generationId == null ? "problem-" + problem.getId() : generationId));
        candidates.forEach(candidate -> scores.put(candidate.getId(), 0));
        for (WrongSample submission : recentUniqueWrongSubmissions(problem)) {
            try {
                Map<String, Boolean> caught = slots.call(() -> runWrongSubmission(
                        attempt, problem, submission, candidates
                ));
                caught.forEach((candidateId, failed) -> {
                    if (Boolean.TRUE.equals(failed)) {
                        scores.computeIfPresent(candidateId, (ignored, score) -> score + 1);
                    }
                });
            } catch (Exception ex) {
                log.warn("Skipping discrimination submission {} for problem {}",
                        submission.submissionId(), problem.getProblemKey(), ex);
            }
        }
        candidates.forEach(candidate -> {
            candidate.setDiscriminationScore(scores.getOrDefault(candidate.getId(), 0));
            candidateMapper.updateById(candidate);
        });
    }

    private List<WrongSample> recentUniqueWrongSubmissions(ProblemEntity problem) {
        List<WrongSample> rows = submissions.wrongSamples(problem.getId(), Math.clamp(properties.getHistoryWaLimit(), 1, 100));
        Map<String, WrongSample> unique = new LinkedHashMap<>();
        for (WrongSample row : rows) {
            if (row.sourceCode() == null) throw new com.example.common.exception.BusinessException(503, "SUBMISSION_FACTS_UNAVAILABLE");
            unique.putIfAbsent(hash(row.sourceCode()), row);
        }
        return new ArrayList<>(unique.values());
    }

    private Map<String, Boolean> runWrongSubmission(
            SandboxExecutionService.ExecutionAttempt attempt,
            ProblemEntity problem,
            WrongSample submission,
            List<AiTestInputCandidateEntity> candidates
    ) {
        Map<String, Boolean> caught = new LinkedHashMap<>();
        candidates.forEach(candidate -> caught.put(candidate.getId(), false));

        Language language;
        try {
            language = Language.valueOf(submission.language());
        } catch (IllegalArgumentException ex) {
            return caught;
        }
        SandboxExecutionService.Compilation compilation = sandbox.compile(
                attempt,
                language,
                submission.sourceCode()
        );
        if (!compilation.success()) return caught;

        var limits = ExecutionLimits.forLanguage(language, problem.getTimeLimitMs(), problem.getMemoryLimitMb());
        for (AiTestInputCandidateEntity candidate : candidates) {
            if (candidate.getExpectedOutput() == null) continue;
            SandboxExecutionService.RunResult run = sandbox.run(
                    attempt,
                    compilation.program(),
                    candidate.getInputData(),
                    limits.timeLimitMs(),
                    limits.memoryLimitMb()
            );
            caught.put(candidate.getId(), isCaught(run, candidate.getExpectedOutput()));
        }
        return caught;
    }

    private boolean isCaught(SandboxExecutionService.RunResult run, String expectedOutput) {
        if (!run.trustedMetrics()) return false;
        if (run.timedOut() || run.memoryExceeded() || run.outputExceeded() || run.exitCode() != 0) {
            return true;
        }
        return !comparator.matches(run.stdout(), expectedOutput);
    }

    private String hash(String sourceCode) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(sourceCode.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
