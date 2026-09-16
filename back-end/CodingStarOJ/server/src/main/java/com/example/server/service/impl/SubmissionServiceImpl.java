package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.pojo.dto.CreateSubmissionDTO;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.CaseStatus;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.pojo.vo.CaseResultVO;
import com.example.pojo.vo.CreateSubmissionVO;
import com.example.pojo.vo.SubmissionVO;
import com.example.server.auth.CurrentUser;
import com.example.server.mapper.SubmissionCaseMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.JudgeService;
import com.example.server.service.ProblemService;
import com.example.server.service.SubmissionService;
import com.example.server.service.UserService;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

@Service
public class SubmissionServiceImpl implements SubmissionService {
    private static final Logger log = LoggerFactory.getLogger(SubmissionServiceImpl.class);
    private static final List<String> ACTIVE_STATUSES = List.of(
            SubmissionStatus.QUEUED.name(),
            SubmissionStatus.COMPILING.name(),
            SubmissionStatus.RUNNING.name()
    );

    private final SubmissionMapper submissionMapper;
    private final SubmissionCaseMapper submissionCaseMapper;
    private final ProblemService problemService;
    private final UserService userService;
    private final JudgeService judgeService;
    private final ExecutorService judgeExecutor;
    private final JudgeProperties judgeProperties;

    public SubmissionServiceImpl(
            SubmissionMapper submissionMapper,
            SubmissionCaseMapper submissionCaseMapper,
            ProblemService problemService,
            UserService userService,
            JudgeService judgeService,
            @Qualifier("judgeExecutor") ExecutorService judgeExecutor,
            JudgeProperties judgeProperties
    ) {
        this.submissionMapper = submissionMapper;
        this.submissionCaseMapper = submissionCaseMapper;
        this.problemService = problemService;
        this.userService = userService;
        this.judgeService = judgeService;
        this.judgeExecutor = judgeExecutor;
        this.judgeProperties = judgeProperties;
    }

    @PostConstruct
    void recoverInterruptedSubmissions() {
        try {
            LocalDateTime now = LocalDateTime.now();
            submissionMapper.update(null, Wrappers.<SubmissionEntity>lambdaUpdate()
                    .in(SubmissionEntity::getStatus,
                            SubmissionStatus.COMPILING.name(), SubmissionStatus.RUNNING.name())
                    .set(SubmissionEntity::getStatus, SubmissionStatus.FAILED.name())
                    .set(SubmissionEntity::getVerdict, Verdict.SYSTEM_ERROR.name())
                    .set(SubmissionEntity::getRuntimeMessage, "Judge interrupted by a server restart")
                    .set(SubmissionEntity::getFinishedAt, now));

            List<SubmissionEntity> queued = submissionMapper.selectList(
                    Wrappers.<SubmissionEntity>lambdaQuery()
                            .eq(SubmissionEntity::getStatus, SubmissionStatus.QUEUED.name())
                            .orderByAsc(SubmissionEntity::getCreatedAt)
            );
            for (SubmissionEntity submission : queued) {
                try {
                    enqueue(submission.getId());
                } catch (RejectedExecutionException ex) {
                    failQueueAdmission(submission.getId(), "Judge queue was full after server restart");
                }
            }
        } catch (Exception ex) {
            log.warn("Unable to recover interrupted submissions during startup", ex);
        }
    }

    @Override
    public synchronized CreateSubmissionVO submit(CreateSubmissionDTO request) {
        if (request == null) throw new BusinessException(400, "request body is required");
        if (request.getProblemId() == null || request.getProblemId().isBlank()) throw new BusinessException(400, "problemId is required");
        if (request.getLanguage() == null) throw new BusinessException(400, "language is required");
        if (request.getSourceCode() == null || request.getSourceCode().isBlank()) throw new BusinessException(400, "sourceCode is required");
        if (request.getSourceCode().getBytes(StandardCharsets.UTF_8).length > judgeProperties.getMaxSourceBytes()) throw new BusinessException(400, "sourceCode is too large");
        // Identity always comes from the session, never from the request body, so a caller
        // cannot submit code under another user's name.
        CurrentUser submitter = userService.requireCurrentUser();
        Long userId = submitter.userId();
        long pending = submissionMapper.selectCount(Wrappers.<SubmissionEntity>lambdaQuery()
                .eq(SubmissionEntity::getUserId, userId)
                .in(SubmissionEntity::getStatus, ACTIVE_STATUSES));
        if (pending >= Math.max(1, judgeProperties.getMaxPendingSubmissionsPerUser())) {
            throw new BusinessException(429, "Too many pending submissions");
        }
        ProblemEntity problem = problemService.getProblemEntity(request.getProblemId());
        if (!submitter.isTeacher() && (Boolean.TRUE.equals(problem.getArchived())
                || "DRAFT".equalsIgnoreCase(problem.getPublicationStatus()))) {
            throw new BusinessException(404, "Problem not found: " + request.getProblemId());
        }
        if (!submitter.isTeacher()) problemService.requireActiveReferenceSolution(problem);
        if (!problemService.supports(problem, request.getLanguage())) throw new BusinessException(400, "language is not supported by this problem");
        SubmissionEntity submission = new SubmissionEntity();
        submission.setUserId(userId);
        submission.setProblemId(problem.getId());
        submission.setProblemKey(problem.getProblemKey());
        submission.setLanguage(request.getLanguage().name());
        submission.setSourceCode(request.getSourceCode());
        submission.setStatus(SubmissionStatus.QUEUED.name());
        submission.setVerdict(Verdict.PENDING.name());
        submission.setCreatedAt(LocalDateTime.now());
        submissionMapper.insert(submission);
        try {
            enqueue(submission.getId());
        } catch (RejectedExecutionException ex) {
            failQueueAdmission(submission.getId(), "Judge queue is full");
            throw new BusinessException(503, "Judge queue is full; try again later");
        }
        return new CreateSubmissionVO(submission.getId(), SubmissionStatus.QUEUED, Verdict.PENDING, submission.getCreatedAt());
    }

    private void enqueue(Long submissionId) {
        judgeExecutor.execute(() -> judgeService.judge(submissionId));
    }

    private void failQueueAdmission(Long submissionId, String message) {
        submissionMapper.update(null,
                Wrappers.<SubmissionEntity>lambdaUpdate()
                        .eq(SubmissionEntity::getId, submissionId)
                        .eq(SubmissionEntity::getStatus, SubmissionStatus.QUEUED.name())
                        .set(SubmissionEntity::getStatus, SubmissionStatus.FAILED.name())
                        .set(SubmissionEntity::getVerdict, Verdict.SYSTEM_ERROR.name())
                        .set(SubmissionEntity::getRuntimeMessage, message)
                        .set(SubmissionEntity::getFinishedAt, LocalDateTime.now()));
    }

    @Override
    public SubmissionVO getSubmission(Long id) {
        CurrentUser viewer = userService.requireCurrentUser();
        SubmissionEntity submission = submissionMapper.selectById(id);
        if (submission == null) throw new BusinessException(404, "Submission not found: " + id);
        // Teachers may inspect any submission; students only their own. Returning 404 rather
        // than 403 avoids confirming that another student's submission id exists.
        if (!viewer.isTeacher() && !viewer.userId().equals(submission.getUserId())) {
            throw new BusinessException(404, "Submission not found: " + id);
        }
        return toResponse(submission, viewer);
    }

    @Override
    public List<SubmissionVO> listRecent() {
        CurrentUser viewer = userService.requireCurrentUser();
        var query = Wrappers.<SubmissionEntity>lambdaQuery();
        if (!viewer.isTeacher()) {
            query.eq(SubmissionEntity::getUserId, viewer.userId());
        }
        query.orderByDesc(SubmissionEntity::getCreatedAt).last("limit 20");
        return submissionMapper.selectList(query).stream().map(item -> toResponse(item, viewer)).toList();
    }

    private SubmissionVO toResponse(SubmissionEntity submission, CurrentUser viewer) {
        SubmissionVO response = new SubmissionVO();
        response.setSubmissionId(submission.getId());
        response.setUserId(submission.getUserId());
        response.setProblemId(submission.getProblemKey());
        response.setLanguage(Language.valueOf(submission.getLanguage()));
        response.setStatus(SubmissionStatus.valueOf(submission.getStatus()));
        response.setVerdict(Verdict.valueOf(submission.getVerdict()));
        response.setCompileOutput(nullToEmpty(submission.getCompileOutput()));
        // runtimeMessage can be the submitted program's raw stderr (JudgeServiceImpl.decide), which
        // the program itself controls and can fill with the contents of hidden test inputs.
        response.setRuntimeMessage(viewer.isTeacher() ? nullToEmpty(submission.getRuntimeMessage()) : summarizeForStudent(submission.getVerdict()));
        response.setCreatedAt(submission.getCreatedAt());
        response.setStartedAt(submission.getStartedAt());
        response.setFinishedAt(submission.getFinishedAt());
        response.setCases(submissionCaseMapper.selectList(Wrappers.<SubmissionCaseEntity>lambdaQuery().eq(SubmissionCaseEntity::getSubmissionId, submission.getId()).orderByAsc(SubmissionCaseEntity::getCaseIndex)).stream().map(item -> toCaseVO(item, viewer)).toList());
        return response;
    }

    private CaseResultVO toCaseVO(SubmissionCaseEntity item, CurrentUser viewer) {
        boolean sample = Boolean.TRUE.equals(item.getSample());
        // Expected output of a hidden case is the answer key. Teachers need it to diagnose;
        // students must not receive it, so it is dropped server-side rather than hidden in the UI.
        boolean revealOutput = viewer.isTeacher() || sample;
        CaseResultVO vo = new CaseResultVO();
        vo.setIndex(item.getCaseIndex());
        vo.setStatus(CaseStatus.valueOf(item.getStatus()));
        vo.setTimeMs(item.getTimeMs());
        long reportedTimeUs = item.getTimeUs() != null && item.getTimeUs() >= 0
                ? item.getTimeUs()
                : Math.max(0, item.getTimeMs() == null ? 0 : item.getTimeMs()) * 1000L;
        vo.setTimeUs(reportedTimeUs);
        vo.setMemoryKb(item.getMemoryKb());
        vo.setMetricsVersion(item.getMetricsVersion() == null || item.getMetricsVersion().isBlank()
                ? "legacy-wall-rss-v1" : item.getMetricsVersion());
        if (viewer.isTeacher()) {
            vo.setCpuTimeUs(item.getCpuTimeUs());
            vo.setWallTimeUs(item.getWallTimeUs());
            vo.setRawMemoryKb(item.getRawMemoryKb());
            vo.setMemoryBaselineKb(item.getMemoryBaselineKb());
        }
        vo.setMessage(revealOutput ? nullToEmpty(item.getMessage()) : summarizeForStudent(item.getStatus()));
        vo.setExpectedOutput(revealOutput ? nullToEmpty(item.getExpectedOutput()) : "");
        vo.setActualOutput(revealOutput ? nullToEmpty(item.getActualOutput()) : "");
        vo.setSample(sample);
        vo.setOutputHidden(!revealOutput);
        return vo;
    }

    /**
     * Replaces a free-text judge message with the verdict name for students. The stored message is
     * often the submitted program's own stderr, so echoing it back would route arbitrary
     * program-controlled data — including hidden test inputs the program read — around the
     * output redaction above.
     */
    private String summarizeForStudent(String status) {
        return status == null ? "" : status.replace('_', ' ').toLowerCase(java.util.Locale.ROOT);
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}

