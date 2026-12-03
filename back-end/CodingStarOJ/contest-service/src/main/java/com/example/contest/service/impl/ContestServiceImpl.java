package com.example.contest.service.impl;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.dto.ContestProblemInputDTO;
import com.example.pojo.dto.SaveContestDTO;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ContestRegistrationEntity;
import com.example.pojo.enums.ContestPhase;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.ContestStatus;
import com.example.pojo.vo.ContestAdminVO;
import com.example.pojo.vo.ContestDetailVO;
import com.example.pojo.vo.ContestProblemVO;
import com.example.pojo.vo.ContestSummaryVO;
import com.example.common.web.auth.CurrentUser;
import com.example.common.problem.ProblemCatalogDirectory;
import com.example.pojo.vo.ProblemReadinessVO;
import com.example.pojo.vo.ProblemCatalogEntryVO;
import com.example.contest.domain.ContestDetailPolicy;
import com.example.contest.mapper.ContestMapper;
import com.example.contest.mapper.ContestProblemMapper;
import com.example.contest.mapper.ContestRegistrationMapper;
import com.example.contest.service.ContestService;

import com.example.contest.coordination.contest.ContestChangeCoordinator;
import com.example.contest.coordination.contest.ContestChangeSnapshot;
import com.example.pojo.vo.ContestOperationVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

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
    private final ProblemCatalogDirectory problemCatalog;
    private final ContestDetailPolicy contestVisibilityService;
    private final CurrentUserAccess userService;
    private final Clock clock;
    private final ContestChangeCoordinator changes;

    @Override
    public ContestOperationVO operation(Long contestId, String operationId) {
        requireTeacher();
        return changes.get(contestId, operationId);
    }

    @Override
    public ContestOperationVO resumeOperation(Long contestId, String operationId) {
        requireTeacher();
        return changes.resume(contestId, operationId);
    }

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
    @Override
    public ContestAdminVO create(SaveContestDTO request) {
        CurrentUser teacher = requireTeacher();
        if (request == null) throw new BusinessException(400,"请求体不能为空");
        String hash = changes.requestHash("CREATE", request, teacher.userId());
        Long replay = changes.replayedContest(request.getOperationId(), hash);
        if (replay != null) return toAdmin(requireContest(replay), changes.get(replay, request.getOperationId()));
        ValidatedContest values = validateRequest(request);
        LocalDateTime now = LocalDateTime.now(clock);
        ContestEntity contest = new ContestEntity();
        apply(contest, values);
        if (contest.getProblemsPublic() == null) contest.setProblemsPublic(Boolean.FALSE);
        contest.setStatus(ContestStatus.DRAFT.name());
        contest.setCreatedBy(teacher.userId());
        contest.setCreatedAt(now);
        contest.setUpdatedAt(now);
        var created = changes.create(new ContestChangeSnapshot(
                contest, List.of(), values.requestedProblems()), request.getOperationId(), hash);
        return toAdmin(requireContest(created.contestId()), created.operation());
    }

    /** 更新：草稿全量替换赛题；已发布只允许改文案、延长结束时间与报名窗口。 */
    @Override
    public ContestAdminVO update(Long contestId, SaveContestDTO request) {
        CurrentUser teacher = requireTeacher();
        if (request == null) throw new BusinessException(400,"请求体不能为空");
        String hash = changes.requestHash("UPDATE", request, teacher.userId());
        Long replay = changes.replayedContest(request.getOperationId(), hash);
        if (replay != null) {
            if (!contestId.equals(replay)) throw new BusinessException(409,"OPERATION_ID_CONFLICT");
            return toAdmin(requireContest(replay), changes.get(replay, request.getOperationId()));
        }
        var expected = changes.snapshot(contestId);
        if (expected.contest() == null) throw new BusinessException(404,"CONTEST_NOT_FOUND");
        var contest = new ContestEntity();
        org.springframework.beans.BeanUtils.copyProperties(expected.contest(), contest);
        List<ContestProblemInputDTO> requested = null;
        ContestStatus status = ContestStatus.from(contest.getStatus());
        if (status == ContestStatus.CANCELLED) {
            // Cancelled is terminal; the only writable field left is the release switch, which
            // decides whether the problems go back to the public library.
            if (request != null && request.getProblemsPublic() != null) {
                contest.setProblemsPublic(request.getProblemsPublic());
                contest.setUpdatedAt(LocalDateTime.now(clock));
                var receipt = changes.accept("UPDATE", request.getOperationId(), hash, expected,
                        new ContestChangeSnapshot(contest, expected.problems()));
                return toAdmin(requireContest(contestId), receipt);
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
            requested = values.requestedProblems();
        } else {
            updatePublished(contest, request);
        }
        var receipt = changes.accept("UPDATE", request.getOperationId(), hash, expected,
                new ContestChangeSnapshot(contest,
                        requested == null ? expected.problems() : List.of(), requested));
        return toAdmin(requireContest(contestId), receipt);
    }
    /** Accept a durable intent; readiness and reservation run outside this request's local locks. */
    @Override
    public ContestAdminVO publish(Long contestId) {
        return publish(contestId, null);
    }

    @Override
    public ContestAdminVO publish(Long contestId, String operationId) {
        CurrentUser teacher = requireTeacher();
        String hash = changes.requestHash("PUBLISH", contestId, teacher.userId());
        Long replay = changes.replayedContest(operationId, hash);
        if (replay != null) return toAdmin(requireContest(replay), changes.get(replay, operationId));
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
        var target = new ContestEntity();
        org.springframework.beans.BeanUtils.copyProperties(contest, target);
        target.setStatus(ContestStatus.PUBLISHED.name());
        var receipt = changes.accept("PUBLISH", operationId, hash,
                new ContestChangeSnapshot(contest, contestProblems),
                new ContestChangeSnapshot(target, contestProblems));
        return toAdmin(requireContest(contestId), receipt);
    }

    /** 取消：只有尚未开始的 PUBLISHED 竞赛可以取消，取消即终态。 */
    @Override
    public ContestAdminVO cancel(Long contestId) {
        return cancel(contestId, null);
    }

    @Override
    public ContestAdminVO cancel(Long contestId, String operationId) {
        CurrentUser teacher = requireTeacher();
        String hash = changes.requestHash("CANCEL",contestId,teacher.userId());
        Long replay = changes.replayedContest(operationId, hash);
        if (replay != null) return toAdmin(requireContest(replay), changes.get(replay, operationId));
        var expected = changes.snapshot(contestId);
        if (expected.contest() == null) throw new BusinessException(404,"CONTEST_NOT_FOUND");
        var contest = new ContestEntity();
        org.springframework.beans.BeanUtils.copyProperties(expected.contest(),contest);
        if (ContestStatus.from(contest.getStatus()) != ContestStatus.PUBLISHED) {
            throw new BusinessException(409, "CONTEST_NOT_DRAFT");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (contest.getStartAt() == null || !now.isBefore(contest.getStartAt())) {
            throw new BusinessException(409, "CONTEST_ALREADY_STARTED");
        }
        contest.setStatus(ContestStatus.CANCELLED.name());
        contest.setUpdatedAt(now);
        var receipt = changes.accept("CANCEL",operationId,hash,expected,
                new ContestChangeSnapshot(contest,expected.problems()));
        return toAdmin(requireContest(contestId), receipt);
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
        // The journal rechecks the trusted clock while locking the contest during application.
    }

    /**
     * 校验创建/草稿更新请求；题目标识解析由持久操作异步完成。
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
        if (inputs.size() > 200) throw new BusinessException(400,"Too many contest problems");
        List<ContestProblemInputDTO> scored = new ArrayList<>();
        Set<String> keys = new java.util.HashSet<>();
        for (var input : inputs) {
            if (input == null || input.getProblemKey() == null || input.getProblemKey().isBlank()) {
                throw new BusinessException(400,"problemKey 不能为空");
            }
            String key = input.getProblemKey().trim();
            if (!keys.add(key)) throw new BusinessException(409,"同一道题不能重复加入竞赛: " + key);
            var choice = new ContestProblemInputDTO();
            choice.setProblemKey(key); choice.setScore(normalizeScore(scoringMode,input.getScore()));
            scored.add(choice);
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
            var readiness = problemCatalog.readiness(key);
            requireUsableProblem(readiness);
            result.add(new ResolvedProblem(readiness.facts().problemId(), input.getScore()));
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

    private void requireUsableProblem(ProblemReadinessVO readiness) {
        if (readiness == null) throw new BusinessException(503, "PROBLEM_FACTS_UNAVAILABLE");
        if (!readiness.usable()) throw new BusinessException(409, "CONTEST_PROBLEM_NOT_READY");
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
        var problems = problemCatalog.names(rows.stream().map(ContestProblemEntity::getProblemId).toList());
        List<ContestProblemVO> result = new ArrayList<>(rows.size());
        for (ContestProblemEntity row : rows) {
            ProblemCatalogEntryVO problem = problems.get(row.getProblemId());
            if (problem == null) throw new BusinessException(503, "PROBLEM_FACTS_UNAVAILABLE");
            result.add(toProblemVO(row, problem));
        }
        return result;
    }

    private ContestProblemVO toProblemVO(ContestProblemEntity row, ProblemCatalogEntryVO problem) {
        ContestProblemVO vo = new ContestProblemVO();
        vo.setProblemId(row.getProblemId());
        vo.setProblemKey(problem == null ? null : problem.problemKey());
        vo.setTitle(problem == null ? null : problem.title());
        vo.setOrderIndex(row.getOrderIndex());
        vo.setScore(row.getScore());
        return vo;
    }


    /** 管理视图包含报名人数统计与完整题目列表。 */
    private ContestAdminVO toAdmin(ContestEntity contest) {
        return toAdmin(contest, changes.latest(contest.getId()));
    }

    private ContestAdminVO toAdmin(ContestEntity contest, ContestOperationVO operation) {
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
        vo.setOperation(operation);
        try {
            vo.setProblems(loadProblemVOs(contest.getId()));
        } catch (BusinessException failure) {
            if (failure.getCode() != 503 || vo.getOperation() == null) throw failure;
            // Management must still expose durable progress while display metadata is unavailable.
            vo.setProblemMetadataAvailable(false);
            vo.setProblems(loadContestProblems(contest.getId()).stream().map(row -> toProblemVO(row,null)).toList());
        }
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
                                    List<ContestProblemInputDTO> requestedProblems) {
    }
}
