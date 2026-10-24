package com.example.server.service.impl;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.dto.ContestProblemInputDTO;
import com.example.pojo.dto.SaveContestDTO;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ContestRegistrationEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.enums.ContestPhase;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.ContestStatus;
import com.example.pojo.enums.ProblemPublicationStatus;
import com.example.pojo.vo.ContestAdminVO;
import com.example.pojo.vo.ContestDetailVO;
import com.example.pojo.vo.ContestProblemVO;
import com.example.pojo.vo.ContestSummaryVO;
import com.example.common.web.auth.CurrentUser;
import com.example.server.mapper.ContestMapper;
import com.example.server.mapper.ContestProblemMapper;
import com.example.server.mapper.ContestRegistrationMapper;
import com.example.server.mapper.ProblemMapper;
import com.example.server.service.ContestVisibilityService;
import com.example.server.service.ProblemService;
import com.example.server.mapper.ProblemSolutionMapper;
import com.example.server.service.ContestService;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.Objects;

/**
 * 竞赛编排服务：教师负责草稿、发布、取消与勘误；学生只读已发布/已取消的竞赛。
 *
 * <p>状态只持久化 DRAFT / PUBLISHED / CANCELLED，RUNNING 与 ENDED 由开始、结束时间推导；
 * 发布后题目集、顺序、分值与开始时间冻结，已开始的竞赛不可取消。</p>
 */
@Service
@RequiredArgsConstructor
public class ContestServiceImpl implements ContestService {
    private static final int MAX_TITLE_LENGTH = 255;
    /** IOI 赛制在教师未显式给分时使用的默认分值。 */
    private static final int DEFAULT_IOI_SCORE = 100;

    private final ContestMapper contestMapper;
    private final ContestProblemMapper contestProblemMapper;
    private final ContestRegistrationMapper contestRegistrationMapper;
    private final ProblemMapper problemMapper;
    private final ProblemSolutionMapper problemSolutionMapper;
    private final ProblemService problemService;
    private final ContestVisibilityService contestVisibilityService;
    private final CurrentUserAccess userService;
    private final Clock clock;

    /** 公开列表只返回已发布与已取消的竞赛，草稿只出现在教师管理中。 */
    @Override
    public List<ContestSummaryVO> listVisible() {
        CurrentUser viewer = optionalCurrentUser();
        LocalDateTime now = LocalDateTime.now(clock);
        List<ContestEntity> contests = contestMapper.selectList(Wrappers.<ContestEntity>lambdaQuery()
                .in(ContestEntity::getStatus, ContestStatus.PUBLISHED.name(), ContestStatus.CANCELLED.name())
                .orderByDesc(ContestEntity::getStartAt)
                .orderByDesc(ContestEntity::getId));
        List<ContestSummaryVO> result = new ArrayList<>();
        if (contests == null) return result;
        for (ContestEntity contest : contests) {
            ContestSummaryVO vo = new ContestSummaryVO();
            vo.setContestId(contest.getId());
            vo.setTitle(contest.getTitle());
            vo.setScoringMode(ContestScoringMode.from(contest.getScoringMode()));
            vo.setStatus(ContestStatus.from(contest.getStatus()));
            vo.setPhase(phaseOf(contest, now));
            vo.setStartAt(contest.getStartAt());
            vo.setEndAt(contest.getEndAt());
            vo.setRegistrationStartAt(contest.getRegistrationStartAt());
            vo.setRegistrationEndAt(contest.getRegistrationEndAt());
            vo.setRegistrationOpen(isRegistrationOpen(contest, now));
            vo.setRegistered(viewer != null && isRegistered(contest.getId(), viewer.userId()));
            result.add(vo);
        }
        return result;
    }

    /** 详情：草稿对非教师返回 404；赛前题目集对非教师完全隐藏且不暴露数量。 */
    @Override
    public ContestDetailVO getDetail(Long contestId) {
        ContestEntity contest = requireContest(contestId);
        CurrentUser viewer = optionalCurrentUser();
        boolean teacher = viewer != null && viewer.isTeacher();
        ContestStatus status = ContestStatus.from(contest.getStatus());
        if (status == ContestStatus.DRAFT && !teacher) {
            throw new BusinessException(404, "CONTEST_NOT_FOUND");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        boolean registered = viewer != null && isRegistered(contestId, viewer.userId());
        ContestDetailVO vo = new ContestDetailVO();
        vo.setContestId(contest.getId());
        vo.setTitle(contest.getTitle());
        vo.setDescription(contest.getDescription());
        vo.setScoringMode(ContestScoringMode.from(contest.getScoringMode()));
        vo.setStatus(status);
        vo.setPhase(phaseOf(contest, now));
        vo.setStartAt(contest.getStartAt());
        vo.setEndAt(contest.getEndAt());
        vo.setRegistrationStartAt(contest.getRegistrationStartAt());
        vo.setRegistrationEndAt(contest.getRegistrationEndAt());
        vo.setRegistered(registered);
        vo.setRegistrationOpen(isRegistrationOpen(contest, now));
        // The detail problem set follows one admission rule owned by ContestVisibilityService so
        // the detail page, the library entries and submission admission cannot drift apart.
        boolean problemsHidden = contestVisibilityService.problemsHiddenInDetail(
                contest, teacher, registered, now);
        vo.setProblemsHidden(problemsHidden);
        if (!problemsHidden) vo.setProblems(loadProblemVOs(contestId));
        return vo;
    }


    @Override
    public List<ContestAdminVO> listForManagement() {
        requireTeacher();
        List<ContestEntity> contests = contestMapper.selectList(Wrappers.<ContestEntity>lambdaQuery()
                .orderByDesc(ContestEntity::getStartAt)
                .orderByDesc(ContestEntity::getId));
        List<ContestAdminVO> result = new ArrayList<>();
        if (contests == null) return result;
        for (ContestEntity contest : contests) result.add(toAdmin(contest));
        return result;
    }

    @Override
    public ContestAdminVO getForManagement(Long contestId) {
        requireTeacher();
        return toAdmin(requireContest(contestId));
    }

    /** 创建草稿：校验窗口与赛题可用性，ICPC 分值统一写入占位 1。 */
    @Transactional
    @Override
    public ContestAdminVO create(SaveContestDTO request) {
        CurrentUser teacher = requireTeacher();
        ValidatedContest values = validateRequest(request);
        LocalDateTime now = LocalDateTime.now(clock);
        ContestEntity contest = new ContestEntity();
        apply(contest, values);
        if (contest.getProblemsPublic() == null) contest.setProblemsPublic(Boolean.FALSE);
        contest.setStatus(ContestStatus.DRAFT.name());
        contest.setCreatedBy(teacher.userId());
        contest.setCreatedAt(now);
        contest.setUpdatedAt(now);
        contestMapper.insert(contest);
        insertProblems(contest.getId(), values.problems(), now);
        return toAdmin(contest);
    }

    /** 更新：草稿全量替换赛题；已发布只允许改文案、延长结束时间与报名窗口。 */
    @Transactional
    @Override
    public ContestAdminVO update(Long contestId, SaveContestDTO request) {
        requireTeacher();
        requireContest(contestId);
        // 先锁竞赛行，避免与发布/取消并发交叉。
        if (contestMapper.lockById(contestId) == null) {
            throw new BusinessException(404, "CONTEST_NOT_FOUND");
        }
        ContestEntity contest = requireContest(contestId);
        ContestStatus status = ContestStatus.from(contest.getStatus());
        if (status == ContestStatus.CANCELLED) {
            // Cancelled is terminal; the only writable field left is the release switch, which
            // decides whether the problems go back to the public library.
            if (request != null && request.getProblemsPublic() != null) {
                contest.setProblemsPublic(request.getProblemsPublic());
                contest.setUpdatedAt(LocalDateTime.now(clock));
                contestMapper.updateById(contest);
                return toAdmin(contest);
            }
            throw new BusinessException(409, "CONTEST_CANCELLED");
        }
        if (status == ContestStatus.DRAFT) {
            ValidatedContest values = validateRequest(request);
            // freeze_at follows the same "omitted/null keeps the stored value" rule as
            // problems_public; this release offers no way to clear it.
            LocalDateTime previousFreezeAt = contest.getFreezeAt();
            apply(contest, values);
            if (values.freezeAt() == null) contest.setFreezeAt(previousFreezeAt);
            LocalDateTime now = LocalDateTime.now(clock);
            contest.setUpdatedAt(now);
            contestMapper.updateById(contest);
            // 草稿允许全量替换题目列表：先删后插，orderIndex 从 1 连续递增。
            contestProblemMapper.delete(Wrappers.<ContestProblemEntity>lambdaQuery()
                    .eq(ContestProblemEntity::getContestId, contestId));
            insertProblems(contestId, values.problems(), now);
        } else {
            updatePublished(contest, request);
        }
        return toAdmin(contest);
    }
    /**
     * 发布：锁竞赛后再校验状态与赛题；同时按 problemId 升序锁题目行，
     * 避免两个竞赛并发发布同一题目时绕过“一个题目只属于一个进行中竞赛”的约束。
     */
    @Transactional
    @Override
    public ContestAdminVO publish(Long contestId) {
        requireTeacher();
        if (contestMapper.lockById(contestId) == null) {
            throw new BusinessException(404, "CONTEST_NOT_FOUND");
        }
        ContestEntity contest = requireContest(contestId);
        if (ContestStatus.from(contest.getStatus()) != ContestStatus.DRAFT) {
            throw new BusinessException(409, "CONTEST_NOT_DRAFT");
        }
        List<ContestProblemEntity> contestProblems = loadContestProblems(contestId);
        // The publish gate short-circuits in a fixed order so each failure maps to exactly
        // one stable error code.
        if (contestProblems.isEmpty()) {
            throw new BusinessException(409, "CONTEST_HAS_NO_PROBLEM");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (contest.getStartAt() == null || !now.isBefore(contest.getStartAt())) {
            throw new BusinessException(409, "CONTEST_START_TIME_ELAPSED");
        }
        // Lock problems in ascending id order to avoid deadlocks between concurrent publishes.
        List<ContestProblemEntity> ordered = contestProblems.stream()
                .sorted(Comparator.comparing(ContestProblemEntity::getProblemId))
                .toList();
        for (ContestProblemEntity contestProblem : ordered) {
            ProblemEntity problem = contestProblem.getProblemId() == null
                    ? null
                    : problemMapper.lockById(contestProblem.getProblemId()) == null
                    ? null
                    : problemMapper.selectById(contestProblem.getProblemId());
            requirePublishableProblem(problem, contestProblem.getProblemId());
            if (!problemService.hasActiveReferenceSolution(problem.getId())) {
                throw new BusinessException(409,
                        "CONTEST_PROBLEM_NOT_READY: missing active reference solution, problemId=" + problem.getId());
            }
            boolean hasHiddenCase = problemService.listTestCases(problem.getId()).stream()
                    .anyMatch(testCase -> !Boolean.TRUE.equals(testCase.getSample()));
            if (!hasHiddenCase) {
                throw new BusinessException(409,
                        "CONTEST_PROBLEM_NOT_READY: no hidden test case, problemId=" + problem.getId());
            }
        }
        contest.setStatus(ContestStatus.PUBLISHED.name());
        contest.setUpdatedAt(now);
        contestMapper.updateById(contest);
        return toAdmin(contest);
    }

    /** 取消：只有尚未开始的 PUBLISHED 竞赛可以取消，取消即终态。 */
    @Transactional
    @Override
    public ContestAdminVO cancel(Long contestId) {
        requireTeacher();
        if (contestMapper.lockById(contestId) == null) {
            throw new BusinessException(404, "CONTEST_NOT_FOUND");
        }
        ContestEntity contest = requireContest(contestId);
        if (ContestStatus.from(contest.getStatus()) != ContestStatus.PUBLISHED) {
            throw new BusinessException(409, "CONTEST_NOT_DRAFT");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (contest.getStartAt() == null || !now.isBefore(contest.getStartAt())) {
            throw new BusinessException(409, "CONTEST_ALREADY_STARTED");
        }
        contest.setStatus(ContestStatus.CANCELLED.name());
        contest.setUpdatedAt(now);
        contestMapper.updateById(contest);
        return toAdmin(contest);
    }

    /** 已发布竞赛的受限更新：冻结字段必须与当前一致，只能延长结束时间。 */
    private void updatePublished(ContestEntity contest, SaveContestDTO request) {
        if (request == null) throw new BusinessException(400, "请求体不能为空");
        ContestScoringMode requestedMode = ContestScoringMode.from(request.getScoringMode());
        if (request.getScoringMode() != null && requestedMode == null) {
            throw new BusinessException(400, "scoringMode 必须是 ICPC 或 IOI");
        }
        if (requestedMode != null && requestedMode != ContestScoringMode.from(contest.getScoringMode())) {
            throw new BusinessException(409, "竞赛已发布，赛制不可修改");
        }
        if (request.getStartAt() != null && !request.getStartAt().equals(contest.getStartAt())) {
            throw new BusinessException(409, "竞赛已发布，开始时间不可修改");
        }
        LocalDateTime nowForWindow = LocalDateTime.now(clock);
        // end_at may only move forward, and only while the contest has not ended yet: moving it
        // after ENDED would resurrect a finished contest and reopen submissions.
        if (request.getEndAt() != null) {
            if (contest.getEndAt() != null && !request.getEndAt().isAfter(contest.getEndAt())) {
                throw new BusinessException(409, "END_AT_NOT_EXTENDABLE");
            }
            if (contest.getEndAt() != null && !nowForWindow.isBefore(contest.getEndAt())) {
                throw new BusinessException(409, "END_AT_NOT_EXTENDABLE");
            }
        }
        LocalDateTime oldEndAt = contest.getEndAt();
        LocalDateTime nextEndAt = request.getEndAt() == null ? oldEndAt : request.getEndAt();
        // 请求中 problems 为空视为“前端未传”，忽略；非空且与当前不一致才视为改动冻结字段。
        if (request.getProblems() != null && !request.getProblems().isEmpty()) {
            ContestScoringMode currentMode = ContestScoringMode.from(contest.getScoringMode());
            List<ResolvedProblem> requested = resolveProblems(request.getProblems()).stream()
                    .map(problem -> new ResolvedProblem(problem.problemId(), normalizeScore(currentMode, problem.score())))
                    .toList();
            if (!sameProblemSet(contest.getId(), requested, currentMode)) {
                throw new BusinessException(409, "竞赛已发布，题目集、顺序与分值不可修改");
            }
        }
        if (request.getTitle() != null) {
            contest.setTitle(requiredText(request.getTitle(), "title", MAX_TITLE_LENGTH));
        }
        if (request.getDescription() != null) {
            contest.setDescription(requiredText(request.getDescription(), "description", Integer.MAX_VALUE));
        }
        LocalDateTime registrationStartAt = request.getRegistrationStartAt() == null
                ? contest.getRegistrationStartAt() : request.getRegistrationStartAt();
        LocalDateTime registrationEndAt = request.getRegistrationEndAt() == null
                ? contest.getRegistrationEndAt() : request.getRegistrationEndAt();
        validateWindow(contest.getStartAt(), nextEndAt, registrationStartAt, registrationEndAt);
        contest.setEndAt(nextEndAt);
        contest.setRegistrationStartAt(registrationStartAt);
        contest.setRegistrationEndAt(registrationEndAt);
        // Omitting or nulling freeze_at means "keep the stored value"; this release offers no
        // way to clear it.
        if (request.getProblemsPublic() != null) {
            contest.setProblemsPublic(request.getProblemsPublic());
        }
        if (request.getFreezeAt() != null) {
            if (request.getFreezeAt().isBefore(contest.getStartAt())
                    || !request.getFreezeAt().isBefore(nextEndAt)) {
                throw new BusinessException(400, "FREEZE_AT_OUT_OF_RANGE");
            }
            contest.setFreezeAt(request.getFreezeAt());
        }
        contest.setUpdatedAt(nowForWindow);
        // Requested a new end_at: the window probe must be part of the write, so "read while not
        // ENDED, write after ENDED" fails as a stable 409 instead of resurrecting a finished
        // contest. The CAS on the stored end_at also serializes two concurrent extensions.
        if (request.getEndAt() != null) {
            int extended = contestMapper.updateMutableFieldsIfEndAtUnchanged(
                    contest.getId(), oldEndAt, nextEndAt,
                    contest.getTitle(), contest.getDescription(),
                    registrationStartAt, registrationEndAt, contest.getFreezeAt(), nowForWindow,
                    nowForWindow);
            if (extended == 0) {
                throw new BusinessException(409, "END_AT_NOT_EXTENDABLE");
            }
            return;
        }
        // No end_at change: title/description/registration window/freeze_at/problems_public stay
        // editable after ENDED, because releasing the problems is exactly the decision a teacher
        // makes once a contest is over. The row was already locked by lockById() earlier in this
        // transaction, so this write cannot race with an extension; it re-writes the end_at it
        // just read, which is the stored value, and therefore resurrects nothing.
        contestMapper.updateById(contest);
    }

    /**
     * 校验创建/草稿更新请求，并把题目 key 解析为 problemId。
     * 草稿允许零题："至少一道赛题"只在发布时校验。
     */
    private ValidatedContest validateRequest(SaveContestDTO request) {
        if (request == null) throw new BusinessException(400, "请求体不能为空");
        String title = requiredText(request.getTitle(), "title", MAX_TITLE_LENGTH);
        String description = requiredText(request.getDescription(), "description", Integer.MAX_VALUE);
        ContestScoringMode scoringMode = ContestScoringMode.from(request.getScoringMode());
        if (scoringMode == null) throw new BusinessException(400, "scoringMode 必须是 ICPC 或 IOI");
        validateWindow(request.getStartAt(), request.getEndAt(),
                request.getRegistrationStartAt(), request.getRegistrationEndAt());
        if (request.getFreezeAt() != null
                && (request.getFreezeAt().isBefore(request.getStartAt())
                || !request.getFreezeAt().isBefore(request.getEndAt()))) {
            throw new BusinessException(400, "FREEZE_AT_OUT_OF_RANGE");
        }
        List<ContestProblemInputDTO> inputs = request.getProblems();
        if (inputs == null) throw new BusinessException(400, "problems 不能为 null");
        List<ResolvedProblem> problems = resolveProblems(inputs);
        List<ResolvedProblem> scored = new ArrayList<>(problems.size());
        for (ResolvedProblem problem : problems) {
            scored.add(new ResolvedProblem(problem.problemId(), normalizeScore(scoringMode, problem.score())));
        }
        return new ValidatedContest(title, description, scoringMode.name(),
                request.getStartAt(), request.getEndAt(),
                request.getRegistrationStartAt(), request.getRegistrationEndAt(),
                request.getFreezeAt(), request.getProblemsPublic(), scored);
    }

    /** 把 problemKey 解析为 problemId，并校验题目已发布、未归档且有可用标程。空列表合法。 */
    private List<ResolvedProblem> resolveProblems(List<ContestProblemInputDTO> inputs) {
        if (inputs == null || inputs.isEmpty()) return List.of();
        Map<String, Integer> seenKeys = new LinkedHashMap<>();
        List<ResolvedProblem> result = new ArrayList<>(inputs.size());
        for (ContestProblemInputDTO input : inputs) {
            if (input == null) throw new BusinessException(400, "赛题条目不能为空");
            String key = input.getProblemKey() == null ? null : input.getProblemKey().trim();
            if (key == null || key.isEmpty()) throw new BusinessException(400, "problemKey 不能为空");
            if (seenKeys.putIfAbsent(key, 1) != null) {
                throw new BusinessException(409, "同一道题不能重复加入竞赛: " + key);
            }
            ProblemEntity problem = problemMapper.selectOne(Wrappers.<ProblemEntity>lambdaQuery()
                    .eq(ProblemEntity::getProblemKey, key));
            // 保存流程中 key 解析不到按资源不存在处理（404）。
            if (problem == null) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
            requireUsableProblem(problem, key);
            if (problemSolutionMapper.selectCount(Wrappers.<ProblemSolutionEntity>lambdaQuery()
                    .eq(ProblemSolutionEntity::getProblemId, problem.getId())
                    .eq(ProblemSolutionEntity::getActive, true)) <= 0) {
                throw new BusinessException(409, "CONTEST_PROBLEM_NOT_READY");
            }
            result.add(new ResolvedProblem(problem.getId(), input.getScore()));
        }
        return result;
    }

    /**
     * 分值归一化：ICPC 固定占位 1；IOI 缺省 100，显式非正数直接拒绝。
     * 发布后的对比也必须复用该规则，否则显式 0 会被误判为“与当前不同”而返回 409。
     */
    private Integer normalizeScore(ContestScoringMode scoringMode, Integer score) {
        if (scoringMode == ContestScoringMode.ICPC) return 1;
        if (score == null) return DEFAULT_IOI_SCORE;
        if (score <= 0 || score > 100000) throw new BusinessException(400, "SCORE_OUT_OF_RANGE");
        return score;
    }

    /**
     * 发布路径上的题目校验：题目不存在、已归档、未发布都视为冲突（409）。
     * 发布是“冻结流转”，与保存时的 404 语义刻意区分。
     */
    private void requirePublishableProblem(ProblemEntity problem, Object identifier) {
        if (problem == null) throw new BusinessException(409, "CONTEST_PROBLEM_NOT_READY");
        if (Boolean.TRUE.equals(problem.getArchived())
                || !ProblemPublicationStatus.PUBLISHED.name().equals(problem.getPublicationStatus())) {
            throw new BusinessException(409, "CONTEST_PROBLEM_NOT_READY");
        }
    }

    /** 题目必须已发布、未归档，否则不允许加入竞赛。 */
    private void requireUsableProblem(ProblemEntity problem, Object identifier) {
        if (problem == null) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        if (Boolean.TRUE.equals(problem.getArchived())
                || !ProblemPublicationStatus.PUBLISHED.name().equals(problem.getPublicationStatus())) {
            throw new BusinessException(409, "CONTEST_PROBLEM_NOT_READY");
        }
    }

    /** 窗口校验：结束晚于开始、报名结束不晚于竞赛结束、报名开始早于报名结束。 */
    private void validateWindow(LocalDateTime startAt, LocalDateTime endAt,
                                LocalDateTime registrationStartAt, LocalDateTime registrationEndAt) {
        if (startAt == null) throw new BusinessException(400, "startAt 不能为空");
        if (endAt == null) throw new BusinessException(400, "endAt 不能为空");
        if (!endAt.isAfter(startAt)) throw new BusinessException(400, "WINDOW_INVALID");
        if (registrationStartAt == null) throw new BusinessException(400, "registrationStartAt 不能为空");
        if (registrationEndAt == null) throw new BusinessException(400, "registrationEndAt 不能为空");
        if (!registrationEndAt.isAfter(registrationStartAt)) {
            throw new BusinessException(400, "WINDOW_INVALID");
        }
        if (registrationEndAt.isAfter(endAt)) {
            throw new BusinessException(400, "WINDOW_INVALID");
        }
    }

    private void apply(ContestEntity contest, ValidatedContest values) {
        contest.setTitle(values.title());
        contest.setDescription(values.description());
        contest.setScoringMode(values.scoringMode());
        contest.setStartAt(values.startAt());
        contest.setEndAt(values.endAt());
        contest.setRegistrationStartAt(values.registrationStartAt());
        contest.setRegistrationEndAt(values.registrationEndAt());
        contest.setFreezeAt(values.freezeAt());
        // Omitted/null means "keep the stored value"; creation defaults to false in create().
        if (values.problemsPublic() != null) contest.setProblemsPublic(values.problemsPublic());
    }

    private void insertProblems(Long contestId, List<ResolvedProblem> problems, LocalDateTime now) {
        int orderIndex = 1;
        for (ResolvedProblem problem : problems) {
            ContestProblemEntity row = new ContestProblemEntity();
            row.setContestId(contestId);
            row.setProblemId(problem.problemId());
            row.setOrderIndex(orderIndex++);
            row.setScore(problem.score());
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            contestProblemMapper.insert(row);
        }
    }

    /** 比较请求题目集与当前持久化题目集是否完全一致（题目、顺序、分值）。 */
    private boolean sameProblemSet(Long contestId, List<ResolvedProblem> requested, ContestScoringMode currentMode) {
        List<ContestProblemEntity> current = loadContestProblems(contestId);
        if (current.size() != requested.size()) return false;
        for (int i = 0; i < current.size(); i++) {
            ContestProblemEntity row = current.get(i);
            ResolvedProblem input = requested.get(i);
            if (!Objects.equals(row.getProblemId(), input.problemId())) return false;
            if (!Objects.equals(row.getScore(), normalizeScore(currentMode, input.score()))) return false;
        }
        return true;
    }
    private ContestEntity requireContest(Long contestId) {
        if (contestId == null) throw new BusinessException(404, "竞赛不存在: null");
        ContestEntity contest = contestMapper.selectById(contestId);
        if (contest == null) throw new BusinessException(404, "CONTEST_NOT_FOUND");
        return contest;
    }

    private List<ContestProblemEntity> loadContestProblems(Long contestId) {
        List<ContestProblemEntity> rows = contestProblemMapper.selectList(Wrappers.<ContestProblemEntity>lambdaQuery()
                .eq(ContestProblemEntity::getContestId, contestId)
                .orderByAsc(ContestProblemEntity::getOrderIndex));
        return rows == null ? List.of() : rows;
    }

    /** 管理视图题目列表按 orderIndex 升序返回，并补齐题目 key 与标题。 */
    private List<ContestProblemVO> loadProblemVOs(Long contestId) {
        List<ContestProblemEntity> rows = loadContestProblems(contestId);
        if (rows.isEmpty()) return List.of();
        Map<Long, ProblemEntity> problems = new LinkedHashMap<>();
        for (ContestProblemEntity row : rows) {
            if (row.getProblemId() == null || problems.containsKey(row.getProblemId())) continue;
            ProblemEntity problem = problemMapper.selectById(row.getProblemId());
            if (problem != null) problems.put(row.getProblemId(), problem);
        }
        List<ContestProblemVO> result = new ArrayList<>(rows.size());
        for (ContestProblemEntity row : rows) {
            ProblemEntity problem = problems.get(row.getProblemId());
            result.add(toProblemVO(row, problem));
        }
        return result;
    }

    private ContestProblemVO toProblemVO(ContestProblemEntity row, ProblemEntity problem) {
        ContestProblemVO vo = new ContestProblemVO();
        vo.setProblemId(row.getProblemId());
        vo.setProblemKey(problem == null ? null : problem.getProblemKey());
        vo.setTitle(problem == null ? null : problem.getTitle());
        vo.setOrderIndex(row.getOrderIndex());
        vo.setScore(row.getScore());
        return vo;
    }


    /** 管理视图包含报名人数统计与完整题目列表。 */
    private ContestAdminVO toAdmin(ContestEntity contest) {
        LocalDateTime now = LocalDateTime.now(clock);
        ContestAdminVO vo = new ContestAdminVO();
        vo.setContestId(contest.getId());
        vo.setTitle(contest.getTitle());
        vo.setDescription(contest.getDescription());
        vo.setScoringMode(ContestScoringMode.from(contest.getScoringMode()));
        vo.setStatus(ContestStatus.from(contest.getStatus()));
        vo.setPhase(phaseOf(contest, now));
        vo.setStartAt(contest.getStartAt());
        vo.setEndAt(contest.getEndAt());
        vo.setRegistrationStartAt(contest.getRegistrationStartAt());
        vo.setRegistrationEndAt(contest.getRegistrationEndAt());
        vo.setFreezeAt(contest.getFreezeAt());
        vo.setProblemsPublic(contest.getProblemsPublic());
        vo.setCreatedBy(contest.getCreatedBy());
        vo.setCreatedAt(contest.getCreatedAt());
        vo.setUpdatedAt(contest.getUpdatedAt());
        vo.setRegistrationCount(countRegistrations(contest.getId()));
        vo.setProblems(loadProblemVOs(contest.getId()));
        return vo;
    }

    private int countRegistrations(Long contestId) {
        return Math.toIntExact(contestRegistrationMapper.selectCount(
                Wrappers.<ContestRegistrationEntity>lambdaQuery()
                        .eq(ContestRegistrationEntity::getContestId, contestId)));
    }

    private boolean isRegistered(Long contestId, Long userId) {
        if (contestId == null || userId == null) return false;
        return contestRegistrationMapper.selectCount(Wrappers.<ContestRegistrationEntity>lambdaQuery()
                .eq(ContestRegistrationEntity::getContestId, contestId)
                .eq(ContestRegistrationEntity::getUserId, userId)) > 0;
    }

    /** 报名窗口为左闭右开区间；已取消的竞赛不再开放报名，与报名服务保持一致。 */
    private boolean isRegistrationOpen(ContestEntity contest, LocalDateTime now) {
        if (ContestStatus.from(contest.getStatus()) != ContestStatus.PUBLISHED) return false;
        LocalDateTime start = contest.getRegistrationStartAt();
        LocalDateTime end = contest.getRegistrationEndAt();
        if (start == null || end == null) return false;
        return !now.isBefore(start) && now.isBefore(end);
    }

    /** 由时间推导展示阶段：CANCELLED 优先，其次按开始/结束时间判断。 */
    private ContestPhase phaseOf(ContestEntity contest, LocalDateTime now) {
        if (ContestStatus.from(contest.getStatus()) == ContestStatus.CANCELLED) return ContestPhase.CANCELLED;
        if (contest.getStartAt() == null || now.isBefore(contest.getStartAt())) return ContestPhase.UPCOMING;
        if (contest.getEndAt() == null || now.isBefore(contest.getEndAt())) return ContestPhase.RUNNING;
        return ContestPhase.ENDED;
    }

    /** 公开读取接口允许匿名；取当前用户失败（401）时降级为匿名，其他异常继续抛出。 */
    private CurrentUser optionalCurrentUser() {
        try {
            return userService.requireCurrentUser();
        } catch (BusinessException ex) {
            if (ex.getCode() == 401) return null;
            throw ex;
        }
    }

    /**
     * Admin endpoints answer with 404 for anonymous and non-teacher callers alike: the platform
     * must not confirm that a management surface (or a role concept) exists.
     */
    @Override
    public void requireTeacherAccess() {
        requireTeacher();
    }

    /** 管理接口要求教师身份；非教师与匿名统一按资源不存在处理。 */
    private CurrentUser requireTeacher() {
        CurrentUser user;
        try {
            user = userService.requireCurrentUser();
        } catch (BusinessException ex) {
            if (ex.getCode() == 401) throw new BusinessException(404, "CONTEST_NOT_FOUND");
            throw ex;
        }
        if (!user.isTeacher()) throw new BusinessException(404, "CONTEST_NOT_FOUND");
        return user;
    }

    private String requiredText(String value, String field, int maxLength) {
        if (value == null || value.trim().isEmpty()) throw new BusinessException(400, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.length() > maxLength) throw new BusinessException(400, field + " 长度超出限制");
        return normalized;
    }

    private record ResolvedProblem(Long problemId, Integer score) {
    }

    private record ValidatedContest(String title, String description, String scoringMode,
                                    LocalDateTime startAt, LocalDateTime endAt,
                                    LocalDateTime registrationStartAt, LocalDateTime registrationEndAt,
                                    LocalDateTime freezeAt, Boolean problemsPublic,
                                    List<ResolvedProblem> problems) {
    }
}
