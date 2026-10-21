package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.dto.CreateSubmissionDTO;
import com.example.pojo.dto.MySubmissionQueryDTO;
import com.example.pojo.dto.SubmissionSummaryRow;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.CaseStatus;
import com.example.pojo.enums.ContestStatus;
import com.example.pojo.enums.EvaluationScoringPolicy;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.pojo.vo.CaseResultVO;
import com.example.pojo.vo.CreateSubmissionVO;
import com.example.pojo.vo.MySubmissionPageVO;
import com.example.pojo.vo.SubmissionSummaryVO;
import com.example.pojo.vo.SubmissionVO;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemFactsVO;
import com.example.common.web.auth.CurrentUser;
import com.example.server.mapper.ContestMapper;
import com.example.server.mapper.ContestProblemMapper;
import com.example.server.mapper.SubmissionCaseMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.ContestRegistrationService;
import com.example.server.service.ContestVisibilityService;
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
import java.time.Clock;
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
    /** 与 oj_submission.problem_key 的列宽一致；更长的筛选值不可能匹配任何行。 */
    private static final int MAX_PROBLEM_KEY_LENGTH = 64;
    private static final int MAX_MINE_PAGE_SIZE = 100;

    private final SubmissionMapper submissionMapper;
    private final SubmissionCaseMapper submissionCaseMapper;
    private final ProblemService problemService;
    private final UserService userService;
    private final JudgeService judgeService;
    private final ExecutorService judgeExecutor;
    private final JudgeProperties judgeProperties;
    private final ContestMapper contestMapper;
    private final ContestProblemMapper contestProblemMapper;
    private final ContestRegistrationService contestRegistrationService;
    private final ContestVisibilityService contestVisibilityService;
    private final Clock clock;
    private final ProblemEvaluationDirectory evaluations;

    public SubmissionServiceImpl(
            SubmissionMapper submissionMapper,
            SubmissionCaseMapper submissionCaseMapper,
            ProblemService problemService,
            UserService userService,
            JudgeService judgeService,
            @Qualifier("judgeExecutor") ExecutorService judgeExecutor,
            JudgeProperties judgeProperties,
            ContestMapper contestMapper,
            ContestProblemMapper contestProblemMapper,
            ContestRegistrationService contestRegistrationService,
            ContestVisibilityService contestVisibilityService,
            Clock clock,
            ProblemEvaluationDirectory evaluations
    ) {
        this.submissionMapper = submissionMapper;
        this.submissionCaseMapper = submissionCaseMapper;
        this.problemService = problemService;
        this.userService = userService;
        this.judgeService = judgeService;
        this.judgeExecutor = judgeExecutor;
        this.judgeProperties = judgeProperties;
        this.contestMapper = contestMapper;
        this.contestProblemMapper = contestProblemMapper;
        this.contestRegistrationService = contestRegistrationService;
        this.contestVisibilityService = contestVisibilityService;
        this.clock = clock;
        this.evaluations = evaluations;
    }

    @PostConstruct
    void recoverInterruptedSubmissions() {
        try {
            LocalDateTime now = LocalDateTime.now(clock);
            submissionMapper.update(null, Wrappers.<SubmissionEntity>lambdaUpdate()
                    .in(SubmissionEntity::getStatus,
                            SubmissionStatus.COMPILING.name(), SubmissionStatus.RUNNING.name())
                    .set(SubmissionEntity::getStatus, SubmissionStatus.FAILED.name())
                    .set(SubmissionEntity::getVerdict, Verdict.SYSTEM_ERROR.name())
                    .set(SubmissionEntity::getRuntimeMessage, "Judge interrupted by a server restart")
                    .set(SubmissionEntity::getFinishedAt, now));

            // Rows that sat in QUEUED past the configured wait limit are a lost hand-off, not a
            // pending judgement: fail them closed so no leaderboard cell shows "待判" forever.
            LocalDateTime queuedCutoff = now.minusNanos(
                    Math.max(1L, judgeProperties.getQueuedTimeoutMs()) * 1_000_000L);
            int reconciled = submissionMapper.update(null, Wrappers.<SubmissionEntity>lambdaUpdate()
                    .eq(SubmissionEntity::getStatus, SubmissionStatus.QUEUED.name())
                    .lt(SubmissionEntity::getCreatedAt, queuedCutoff)
                    .set(SubmissionEntity::getStatus, SubmissionStatus.FAILED.name())
                    .set(SubmissionEntity::getVerdict, Verdict.SYSTEM_ERROR.name())
                    .set(SubmissionEntity::getRuntimeMessage, "Judge queue hand-off timed out")
                    .set(SubmissionEntity::getFinishedAt, now));
            if (reconciled > 0) {
                log.warn("Reconciled {} submission(s) stuck in QUEUED past the {} ms wait limit",
                        reconciled, judgeProperties.getQueuedTimeoutMs());
            }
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
        LocalDateTime now = LocalDateTime.now(clock);
        Long problemId;
        String problemKey;
        ProblemEvaluationVO bound = null;
        if (request.getContestId() != null) {
            ProblemEntity problem = problemService.getProblemEntity(request.getProblemId());
            requireContestSubmissionAllowed(request.getContestId(), problem, submitter, now);
            if (!submitter.isTeacher()) problemService.requireActiveReferenceSolution(problem);
            if (!problemService.supports(problem, request.getLanguage())) {
                throw new BusinessException(400, "language is not supported by this problem");
            }
            problemId = problem.getId();
            problemKey = problem.getProblemKey();
        } else {
            ProblemFactsVO facts = evaluations.getFacts(request.getProblemId());
            requireLibrarySubmissionAllowed(facts, request.getLanguage(), submitter);
            bound = evaluations.capture(facts.problemKey());
            ProblemFactsVO captured = bound.data().problem();
            if (!facts.problemId().equals(captured.problemId()) || !facts.problemKey().equals(captured.problemKey())) {
                throw new BusinessException(409, "Problem changed during submission; try again");
            }
            // Recheck the same admission policy against the exact data being bound.
            requireLibrarySubmissionAllowed(captured, request.getLanguage(), submitter);
            problemId = captured.problemId();
            problemKey = captured.problemKey();
        }
        SubmissionEntity submission = new SubmissionEntity();
        submission.setUserId(userId);
        submission.setProblemId(problemId);
        submission.setProblemKey(problemKey);
        submission.setLanguage(request.getLanguage().name());
        submission.setSourceCode(request.getSourceCode());
        submission.setStatus(SubmissionStatus.QUEUED.name());
        submission.setVerdict(Verdict.PENDING.name());
        submission.setContestId(request.getContestId());
        // Freeze the trial-run identity on the row itself: later role changes must not
        // rewrite who counted as a participant.
        submission.setTestSubmission(
                request.getContestId() != null && submitter.isTeacher());
        submission.setRejudgeRound(0L);
        if (bound != null) {
            submission.setEvaluationVersion(bound.evaluationVersion());
            submission.setEvaluationScoringPolicy(EvaluationScoringPolicy.LIBRARY_FAIL_FAST_V1.name());
        }
        submission.setCreatedAt(now);
        submissionMapper.insert(submission);
        try {
            enqueue(submission.getId());
        } catch (RejectedExecutionException ex) {
            failQueueAdmission(submission.getId(), "Judge queue is full");
            throw new BusinessException(503, "Judge queue is full; try again later");
        }
        return new CreateSubmissionVO(submission.getId(), SubmissionStatus.QUEUED, Verdict.PENDING, submission.getCreatedAt());
    }

    private void requireLibrarySubmissionAllowed(ProblemFactsVO facts, Language language, CurrentUser submitter) {
        if (facts.archived() || (!submitter.isTeacher() && (!"PUBLISHED".equals(facts.publicationStatus())
                || contestVisibilityService.isHiddenFromLibrary(facts.problemId())))) {
            throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        }
        if (!submitter.isTeacher() && !facts.referenceSolutionReady()) {
            throw new BusinessException(409, "Problem is still a draft; verify a reference solution first");
        }
        if (!facts.supportedLanguages().contains(language)) {
            throw new BusinessException(400, "language is not supported by this problem");
        }
    }

    /**
     * Admission gate for a contest submission. Order matters: the contest is resolved first so a
     * submission to an unknown contest is a 404, then the window decides whether the problem set
     * is even visible, and only then the registration and membership of the problem are checked.
     */
    private void requireContestSubmissionAllowed(Long contestId, ProblemEntity problem, CurrentUser submitter,
                                                   LocalDateTime now) {
        ContestEntity contest = contestMapper.selectById(contestId);
        if (contest == null || !ContestStatus.PUBLISHED.name().equals(contest.getStatus())) {
            throw new BusinessException(404, "CONTEST_NOT_FOUND");
        }
        // A teacher trial run is the only exception to the contest window: it is accepted
        // before, during and after the contest, is stamped test_submission=true, and never
        // enters the leaderboard participant set.
        if (!submitter.isTeacher()) {
            if (contest.getStartAt() != null && now.isBefore(contest.getStartAt())) {
                throw new BusinessException(409, "CONTEST_NOT_STARTED");
            }
            if (contest.getEndAt() != null && !now.isBefore(contest.getEndAt())) {
                throw new BusinessException(409, "CONTEST_ENDED");
            }
        }
        ContestProblemEntity link = contestProblemMapper.selectOne(
                Wrappers.<ContestProblemEntity>lambdaQuery()
                        .eq(ContestProblemEntity::getContestId, contestId)
                        .eq(ContestProblemEntity::getProblemId, problem.getId())
        );
        if (link == null) {
            throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        }
        // Teachers may always test their own contest problem without registering.
        if (submitter.isTeacher()) return;
        if (!contestRegistrationService.isRegistered(contestId, submitter.userId())) {
            throw new BusinessException(403, "NOT_REGISTERED");
        }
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
                        .set(SubmissionEntity::getFinishedAt, LocalDateTime.now(clock)));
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

    /**
     * 当前用户自己的提交历史，服务端分页。
     *
     * <p>过滤条件恒定包含 user_id = 当前会话用户，且不区分学生与教师：教师在这里看到的
     * 也只是自己的提交。查看他人提交详情的能力由 {@link #getSubmission(Long)} 保留，
     * 不能被这条列表复用，否则教师账号会把全平台记录当成“我的提交”。</p>
     *
     * <p>列表只读取摘要列，不触碰 submissionCaseMapper——测试点的期望输出是答案。</p>
     */
    @Override
    public MySubmissionPageVO listMine(MySubmissionQueryDTO query) {
        CurrentUser viewer = userService.requireCurrentUser();

        int page = query == null || query.getPage() == null ? 1 : query.getPage();
        if (page < 1) throw new BusinessException(400, "page must be at least 1");
        int pageSize = query == null || query.getPageSize() == null ? 20 : query.getPageSize();
        if (pageSize < 1 || pageSize > MAX_MINE_PAGE_SIZE) {
            throw new BusinessException(400, "pageSize must be between 1 and " + MAX_MINE_PAGE_SIZE);
        }

        String problemKey = normalizeFilter(query == null ? null : query.getProblemId(), MAX_PROBLEM_KEY_LENGTH);
        // 只做白名单校验后原样绑定：用户输入永不进入 SQL 文本，查询语义不会被引号等字符改变。
        String language = normalizeEnumFilter(query == null ? null : query.getLanguage(), Language.class, "language");
        String verdict = normalizeEnumFilter(query == null ? null : query.getVerdict(), Verdict.class, "verdict");

        long total = submissionMapper.countMine(viewer.userId(), problemKey, language, verdict);
        // 用 long 计算 offset：页码乘以每页条数在 int 下会溢出成负数，OFFSET 负数直接报错。
        long offset = (long) (page - 1) * pageSize;
        // 越界页（含 total 为 0）不查询明细，也不在服务端偷偷改页码：返回空列表和真实总数，
        // 由调用方决定是否规范化，契约保持可预期。
        List<SubmissionSummaryRow> rows = total == 0 || offset >= total
                ? List.of()
                : submissionMapper.selectMinePage(viewer.userId(), problemKey, language, verdict, pageSize, offset);

        MySubmissionPageVO result = new MySubmissionPageVO();
        result.setItems(rows.stream().map(this::toSummaryVO).toList());
        result.setPage(page);
        result.setPageSize(pageSize);
        result.setTotal(total);
        result.setTotalPages((int) ((total + pageSize - 1) / pageSize));
        return result;
    }

    /** 去空白；空白按“不筛选”处理，超长按参数错误拒绝而不是截断。 */
    private String normalizeFilter(String value, int maxLength) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.length() > maxLength) throw new BusinessException(400, "problemId is too long");
        return trimmed;
    }

    /** 枚举白名单校验：先 valueOf 再绑定，非法值在进库前就被拒绝。 */
    private <E extends Enum<E>> String normalizeEnumFilter(String value, Class<E> type, String field) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        try {
            return Enum.valueOf(type, trimmed).name();
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(400, "Invalid " + field);
        }
    }

    private SubmissionSummaryVO toSummaryVO(SubmissionSummaryRow row) {
        SubmissionSummaryVO vo = new SubmissionSummaryVO();
        vo.setSubmissionId(row.getSubmissionId());
        // 对外 problemId 是字符串题目编号（problem_key），不是数据库主键。
        vo.setProblemId(row.getProblemId());
        vo.setLanguage(Language.valueOf(row.getLanguage()));
        vo.setStatus(SubmissionStatus.valueOf(row.getStatus()));
        vo.setVerdict(Verdict.valueOf(row.getVerdict()));
        vo.setCreatedAt(row.getCreatedAt());
        return vo;
    }

    private SubmissionVO toResponse(SubmissionEntity submission, CurrentUser viewer) {        SubmissionVO response = new SubmissionVO();
        response.setSubmissionId(submission.getId());
        response.setUserId(submission.getUserId());
        response.setProblemId(submission.getProblemKey());
        response.setLanguage(Language.valueOf(submission.getLanguage()));
        response.setStatus(SubmissionStatus.valueOf(submission.getStatus()));
        response.setVerdict(Verdict.valueOf(submission.getVerdict()));
        response.setEvaluationVersion(submission.getEvaluationVersion());
        response.setEvaluationRound(submission.getRejudgeRound() == null ? 0L : submission.getRejudgeRound());
        response.setEvaluationBasis(submission.getEvaluationVersion() == null ? "LEGACY" : "FIXED");
        response.setScoringPolicy(submission.getEvaluationScoringPolicy());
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
