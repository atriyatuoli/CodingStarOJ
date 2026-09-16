package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.CaseStatus;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.server.judge.SandboxExecutionService;
import com.example.server.judge.remote.SandboxSlots;
import com.example.server.mapper.SubmissionCaseMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.JudgeService;
import com.example.server.service.ProblemService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class JudgeServiceImpl implements JudgeService {
    private static final Logger log = LoggerFactory.getLogger(JudgeServiceImpl.class);
    private static final String SYSTEM_ERROR_MESSAGE = "System error, please contact a teacher";

    private final SubmissionMapper submissionMapper;
    private final SubmissionCaseMapper submissionCaseMapper;
    private final ProblemService problemService;
    private final SandboxExecutionService sandbox;
    private final SandboxSlots slots;

    public JudgeServiceImpl(
            SubmissionMapper submissionMapper,
            SubmissionCaseMapper submissionCaseMapper,
            ProblemService problemService,
            SandboxExecutionService sandbox,
            SandboxSlots slots
    ) {
        this.submissionMapper = submissionMapper;
        this.submissionCaseMapper = submissionCaseMapper;
        this.problemService = problemService;
        this.sandbox = sandbox;
        this.slots = slots;
    }

    @Override
    public void judge(Long submissionId) {
        try {
            slots.run(() -> judgeInSlot(submissionId));
        } catch (Exception ex) {
            log.error("Judge run failed for submission {}", submissionId, ex);
            finish(submissionId, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR, null, SYSTEM_ERROR_MESSAGE);
        }
    }

    private void judgeInSlot(Long submissionId) {
        SubmissionEntity submission = submissionMapper.selectById(submissionId);
        if (submission == null || !SubmissionStatus.QUEUED.name().equals(submission.getStatus())) return;

        // An already queued submission must remain judgeable if a teacher archives its problem.
        ProblemEntity problem = problemService.getProblemEntityIncludingArchived(submission.getProblemKey());
        List<TestCaseEntity> cases = problemService.listTestCases(problem.getId());
        updateSubmission(submissionId, SubmissionStatus.COMPILING, Verdict.PENDING,
                null, null, LocalDateTime.now(), null);

        SandboxExecutionService.Compilation compilation = sandbox.compile(
                "submission-" + submissionId,
                Language.valueOf(submission.getLanguage()),
                submission.getSourceCode()
        );
        if (!compilation.success()) {
            finish(submissionId, SubmissionStatus.FINISHED, Verdict.COMPILE_ERROR,
                    compilation.diagnostics(), compilation.message());
            return;
        }
        if (cases.isEmpty()) {
            finish(submissionId, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR,
                    null, "No test cases are configured");
            return;
        }

        updateSubmission(submissionId, SubmissionStatus.RUNNING, Verdict.PENDING,
                null, null, null, null);
        for (TestCaseEntity testCase : cases) {
            SandboxExecutionService.RunResult run = sandbox.run(
                    "submission-" + submissionId + "-case-" + testCase.getCaseIndex(),
                    compilation.program(),
                    testCase.getInputData(),
                    problem.getTimeLimitMs(),
                    problem.getMemoryLimitMb()
            );
            CaseDecision decision = decide(testCase, run);
            insertCase(submissionId, testCase, decision, run);
            if (decision.status() != CaseStatus.ACCEPTED) {
                finish(submissionId, SubmissionStatus.FINISHED, decision.verdict(), null, decision.message());
                return;
            }
        }
        finish(submissionId, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, "Accepted");
    }

    private CaseDecision decide(TestCaseEntity testCase, SandboxExecutionService.RunResult run) {
        if (!run.trustedMetrics()) {
            return new CaseDecision(CaseStatus.SYSTEM_ERROR, Verdict.SYSTEM_ERROR, SYSTEM_ERROR_MESSAGE);
        }
        if (run.timedOut()) {
            return new CaseDecision(CaseStatus.TIME_LIMIT_EXCEEDED, Verdict.TIME_LIMIT_EXCEEDED,
                    "Time limit exceeded");
        }
        if (run.memoryExceeded()) {
            return new CaseDecision(CaseStatus.MEMORY_LIMIT_EXCEEDED, Verdict.MEMORY_LIMIT_EXCEEDED,
                    "Memory limit exceeded");
        }
        if (run.outputExceeded()) {
            return new CaseDecision(CaseStatus.WRONG_ANSWER, Verdict.WRONG_ANSWER,
                    "Output limit exceeded");
        }
        if (run.exitCode() != 0) {
            String message = run.stderr() == null || run.stderr().isBlank()
                    ? "Runtime error (exit code " + run.exitCode() + ")"
                    : run.stderr();
            return new CaseDecision(CaseStatus.RUNTIME_ERROR, Verdict.RUNTIME_ERROR, message);
        }
        if (!new com.example.common.judge.OutputComparator().matches(
                run.stdout(), testCase.getExpectedOutput())) {
            return new CaseDecision(CaseStatus.WRONG_ANSWER, Verdict.WRONG_ANSWER, "Wrong answer");
        }
        return new CaseDecision(CaseStatus.ACCEPTED, Verdict.ACCEPTED, "Accepted");
    }

    private void insertCase(
            Long submissionId,
            TestCaseEntity testCase,
            CaseDecision decision,
            SandboxExecutionService.RunResult run
    ) {
        SubmissionCaseEntity entity = new SubmissionCaseEntity();
        entity.setSubmissionId(submissionId);
        entity.setCaseIndex(testCase.getCaseIndex());
        entity.setStatus(decision.status().name());
        entity.setTimeMs(run.timeMs());
        entity.setTimeUs(run.timeUs());
        entity.setCpuTimeUs(run.cpuTimeUs());
        entity.setWallTimeUs(run.wallTimeUs());
        entity.setMemoryKb(run.memoryKb());
        entity.setRawMemoryKb(run.rawMemoryKb());
        entity.setMemoryBaselineKb(run.memoryBaselineKb());
        entity.setMetricsVersion(run.metricsVersion());
        entity.setMessage(decision.message());
        entity.setExpectedOutput(testCase.getExpectedOutput());
        entity.setActualOutput(run.stdout());
        entity.setSample(Boolean.TRUE.equals(testCase.getSample()));
        entity.setCreatedAt(LocalDateTime.now());
        submissionCaseMapper.insert(entity);
    }

    private void finish(
            Long id,
            SubmissionStatus status,
            Verdict verdict,
            String compileOutput,
            String runtimeMessage
    ) {
        updateSubmission(id, status, verdict, compileOutput, runtimeMessage, null, LocalDateTime.now());
    }

    private void updateSubmission(
            Long id,
            SubmissionStatus status,
            Verdict verdict,
            String compileOutput,
            String runtimeMessage,
            LocalDateTime startedAt,
            LocalDateTime finishedAt
    ) {
        var update = Wrappers.<SubmissionEntity>lambdaUpdate()
                .eq(SubmissionEntity::getId, id)
                .set(SubmissionEntity::getStatus, status.name())
                .set(SubmissionEntity::getVerdict, verdict.name());
        if (compileOutput != null) update.set(SubmissionEntity::getCompileOutput, compileOutput);
        if (runtimeMessage != null) update.set(SubmissionEntity::getRuntimeMessage, runtimeMessage);
        if (startedAt != null) update.set(SubmissionEntity::getStartedAt, startedAt);
        if (finishedAt != null) update.set(SubmissionEntity::getFinishedAt, finishedAt);
        submissionMapper.update(update);
    }

    private record CaseDecision(CaseStatus status, Verdict verdict, String message) {
    }
}

