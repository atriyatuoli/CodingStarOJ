package com.example.submission.service.impl;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.common.contest.ContestFactsDirectory;
import com.example.pojo.dto.ContestAdmissionDTO;
import com.example.pojo.vo.ContestAdmissionVO;
import com.example.pojo.dto.CreateSubmissionDTO;
import com.example.pojo.dto.MySubmissionQueryDTO;
import com.example.pojo.dto.SubmissionSummaryRow;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.CaseStatus;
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
import com.example.submission.mapper.SubmissionCaseMapper;
import com.example.submission.mapper.SubmissionMapper;
import com.example.submission.dispatch.SubmissionDispatchStore;
import com.example.submission.service.SubmissionService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class SubmissionServiceImpl implements SubmissionService {
    /** 与 oj_submission.problem_key 的列宽一致；更长的筛选值不可能匹配任何行。 */
    private static final int MAX_PROBLEM_KEY_LENGTH = 64;
    private static final int MAX_MINE_PAGE_SIZE = 100;

    private final SubmissionMapper submissionMapper;
    private final SubmissionCaseMapper submissionCaseMapper;
    private final CurrentUserAccess userService;
    private final SubmissionDispatchStore dispatch;
    private final JudgeProperties judgeProperties;
    private final ContestFactsDirectory contestFacts;
    private final Clock clock;
    private final ProblemEvaluationDirectory evaluations;

    public SubmissionServiceImpl(
            SubmissionMapper submissionMapper,
            SubmissionCaseMapper submissionCaseMapper,
            CurrentUserAccess userService,
            JudgeProperties judgeProperties,
            ContestFactsDirectory contestFacts,
            Clock clock,
            ProblemEvaluationDirectory evaluations,
            SubmissionDispatchStore dispatch
    ) {
        this.submissionMapper = submissionMapper;
        this.submissionCaseMapper = submissionCaseMapper;
        this.userService = userService;
        this.dispatch = dispatch;
        this.judgeProperties = judgeProperties;
        this.contestFacts = contestFacts;
        this.clock = clock;
        this.evaluations = evaluations;
    }

    @Override
    public CreateSubmissionVO submit(CreateSubmissionDTO request) {
        // Capture once, before remote identity/facts lookups. No public DTO field can override it.
        LocalDateTime now = LocalDateTime.now(clock);
        if (request == null) throw new BusinessException(400, "request body is required");
        if (request.getProblemId() == null || request.getProblemId().isBlank()) throw new BusinessException(400, "problemId is required");
        if (request.getLanguage() == null) throw new BusinessException(400, "language is required");
        if (request.getSourceCode() == null || request.getSourceCode().isBlank()) throw new BusinessException(400, "sourceCode is required");
        if (request.getSourceCode().getBytes(StandardCharsets.UTF_8).length > judgeProperties.getMaxSourceBytes()) throw new BusinessException(400, "sourceCode is too large");
        if (request.getIdempotencyKey() != null && !request.getIdempotencyKey().matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new BusinessException(400, "idempotencyKey must contain 1-128 ASCII letters, digits, '.', '_', ':' or '-'");
        }
        // Identity always comes from the session, never from the request body, so a caller
        // cannot submit code under another user's name.
        CurrentUser submitter = userService.requireCurrentUser();
        Long userId = submitter.userId();
        CreateSubmissionVO previous = dispatch.replay(userId, request);
        if (previous != null) return previous;
        ProblemFactsVO facts = evaluations.getFacts(request.getProblemId());
        // Preserve the old problem lookup priority before contest window/membership checks.
        if (facts.archived()) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        ContestAdmissionVO admission = null;
        if (request.getContestId() != null) {
            admission = contestFacts.admit(request.getContestId(),
                    new ContestAdmissionDTO(facts.problemId(), userId, submitter.isTeacher(), now));
            requireContestProblemAllowed(facts, request.getLanguage(), submitter);
        } else {
            requireLibrarySubmissionAllowed(facts, request.getLanguage(), submitter);
        }
        ProblemEvaluationVO bound = evaluations.capture(facts.problemKey());
        ProblemFactsVO captured = bound.data().problem();
        if (!facts.problemId().equals(captured.problemId()) || !facts.problemKey().equals(captured.problemKey())) {
            throw new BusinessException(409, "Problem changed during submission; try again");
        }
        // Recheck readiness/language against the exact immutable data being bound.
        if (admission == null) {
            requireLibrarySubmissionAllowed(captured, request.getLanguage(), submitter);
        } else {
            requireContestProblemAllowed(captured, request.getLanguage(), submitter);
        }
        SubmissionEntity submission = new SubmissionEntity();
        submission.setUserId(userId);
        submission.setProblemId(captured.problemId());
        submission.setProblemKey(captured.problemKey());
        submission.setLanguage(request.getLanguage().name());
        submission.setSourceCode(request.getSourceCode());
        submission.setStatus(SubmissionStatus.WAITING_DISPATCH.name());
        submission.setVerdict(Verdict.PENDING.name());
        submission.setContestId(request.getContestId());
        // Freeze the trial-run identity on the row itself: later role changes must not
        // rewrite who counted as a participant.
        submission.setTestSubmission(
                admission != null && admission.testSubmission());
        submission.setRejudgeRound(0L);
        submission.setEvaluationVersion(bound.evaluationVersion());
        submission.setEvaluationCaptureSequence(bound.changeSequence());
        submission.setEvaluationScoringPolicy(admission == null ? EvaluationScoringPolicy.LIBRARY_FAIL_FAST_V1.name()
                : EvaluationScoringPolicy.forContest(admission.scoringMode()).name());
        submission.setEvaluationProblemScore(admission == null ? null : admission.problemScore());
        submission.setCreatedAt(now);
        return dispatch.accept(submission, request);
    }

    private void requireLibrarySubmissionAllowed(ProblemFactsVO facts, Language language, CurrentUser submitter) {
        if (facts.archived() || (!submitter.isTeacher() && (!"PUBLISHED".equals(facts.publicationStatus())
                || contestFacts.hiddenProblemIds(List.of(facts.problemId())).contains(facts.problemId())))) {
            throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        }
        if (!submitter.isTeacher() && !facts.referenceSolutionReady()) {
            throw new BusinessException(409, "Problem is still a draft; verify a reference solution first");
        }
        if (!facts.supportedLanguages().contains(language)) {
            throw new BusinessException(400, "language is not supported by this problem");
        }
    }

    private void requireContestProblemAllowed(ProblemFactsVO facts, Language language, CurrentUser submitter) {
        if (facts.archived()) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        if (!submitter.isTeacher() && !facts.referenceSolutionReady()) {
            throw new BusinessException(409, "Problem is still a draft; verify a reference solution first");
        }
        if (!facts.supportedLanguages().contains(language)) {
            throw new BusinessException(400, "language is not supported by this problem");
        }
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SubmissionVO getSubmission(Long id) {
        CurrentUser viewer = userService.requireCurrentUser();
        SubmissionEntity submission = submissionMapper.selectById(id);
        if (submission == null) throw new BusinessException(404, "Submission not found: " + id);
        // Teachers may inspect any submission; students only their own. Returning 404 rather
        // than 403 avoids confirming that another student's submission id exists.
        if (!viewer.isTeacher() && !viewer.userId().equals(submission.getUserId())) {
            throw new BusinessException(404, "Submission not found: " + id);
        }
        var cases = submissionCaseMapper.selectList(Wrappers.<SubmissionCaseEntity>lambdaQuery()
                .eq(SubmissionCaseEntity::getSubmissionId, id).orderByAsc(SubmissionCaseEntity::getCaseIndex));
        return toResponse(submission, viewer, cases);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<SubmissionVO> listRecent() {
        CurrentUser viewer = userService.requireCurrentUser();
        var query = Wrappers.<SubmissionEntity>lambdaQuery();
        if (!viewer.isTeacher()) {
            query.eq(SubmissionEntity::getUserId, viewer.userId());
        }
        query.orderByDesc(SubmissionEntity::getCreatedAt, SubmissionEntity::getId).last("limit 20");
        var submissions = submissionMapper.selectList(query);
        if (submissions.isEmpty()) return List.of();
        var casesBySubmission = submissionCaseMapper.selectList(Wrappers.<SubmissionCaseEntity>lambdaQuery()
                        .in(SubmissionCaseEntity::getSubmissionId, submissions.stream().map(SubmissionEntity::getId).toList())
                        .orderByAsc(SubmissionCaseEntity::getSubmissionId, SubmissionCaseEntity::getCaseIndex))
                .stream().collect(java.util.stream.Collectors.groupingBy(SubmissionCaseEntity::getSubmissionId));
        return submissions.stream().map(item -> toResponse(item, viewer,
                casesBySubmission.getOrDefault(item.getId(), List.of()))).toList();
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

    private SubmissionVO toResponse(SubmissionEntity submission, CurrentUser viewer, List<SubmissionCaseEntity> cases) {
        SubmissionVO response = new SubmissionVO();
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
        response.setCases(cases.stream().map(item -> toCaseVO(item, viewer)).toList());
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
