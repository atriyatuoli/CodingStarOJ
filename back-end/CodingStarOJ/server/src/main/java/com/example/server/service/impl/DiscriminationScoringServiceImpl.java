package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.judge.OutputComparator;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.entity.AiTestInputCandidateEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.Verdict;
import com.example.judge.api.SandboxExecutionService;
import com.example.server.judge.remote.SandboxSlots;
import com.example.server.mapper.AiTestInputCandidateMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.DiscriminationScoringService;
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

    private final SubmissionMapper submissionMapper;
    private final AiTestInputCandidateMapper candidateMapper;
    private final SandboxExecutionService sandbox;
    private final SandboxSlots slots;
    private final AiGenerationProperties properties;
    private final OutputComparator comparator = new OutputComparator();

    public DiscriminationScoringServiceImpl(
            SubmissionMapper submissionMapper,
            AiTestInputCandidateMapper candidateMapper,
            SandboxExecutionService sandbox,
            SandboxSlots slots,
            AiGenerationProperties properties
    ) {
        this.submissionMapper = submissionMapper;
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
        for (SubmissionEntity submission : recentUniqueWrongSubmissions(problem)) {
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
                        submission.getId(), problem.getProblemKey(), ex);
            }
        }
        candidates.forEach(candidate -> {
            candidate.setDiscriminationScore(scores.getOrDefault(candidate.getId(), 0));
            candidateMapper.updateById(candidate);
        });
    }

    private List<SubmissionEntity> recentUniqueWrongSubmissions(ProblemEntity problem) {
        List<SubmissionEntity> rows = submissionMapper.selectList(
                Wrappers.<SubmissionEntity>lambdaQuery()
                        .eq(SubmissionEntity::getProblemId, problem.getId())
                        .eq(SubmissionEntity::getVerdict, Verdict.WRONG_ANSWER.name())
                        .orderByDesc(SubmissionEntity::getCreatedAt)
                        .last("limit " + Math.max(1, properties.getHistoryWaLimit()))
        );
        Map<String, SubmissionEntity> unique = new LinkedHashMap<>();
        for (SubmissionEntity row : rows) {
            if (row.getSourceCode() != null) unique.putIfAbsent(hash(row.getSourceCode()), row);
        }
        return new ArrayList<>(unique.values());
    }

    private Map<String, Boolean> runWrongSubmission(
            SandboxExecutionService.ExecutionAttempt attempt,
            ProblemEntity problem,
            SubmissionEntity submission,
            List<AiTestInputCandidateEntity> candidates
    ) {
        Map<String, Boolean> caught = new LinkedHashMap<>();
        candidates.forEach(candidate -> caught.put(candidate.getId(), false));

        Language language;
        try {
            language = Language.valueOf(submission.getLanguage());
        } catch (IllegalArgumentException ex) {
            return caught;
        }
        SandboxExecutionService.Compilation compilation = sandbox.compile(
                attempt,
                language,
                submission.getSourceCode()
        );
        if (!compilation.success()) return caught;

        for (AiTestInputCandidateEntity candidate : candidates) {
            if (candidate.getExpectedOutput() == null) continue;
            SandboxExecutionService.RunResult run = sandbox.run(
                    attempt,
                    compilation.program(),
                    candidate.getInputData(),
                    problem.getTimeLimitMs(),
                    problem.getMemoryLimitMb()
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
