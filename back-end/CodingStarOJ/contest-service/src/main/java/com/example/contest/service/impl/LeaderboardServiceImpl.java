package com.example.contest.service.impl;

import com.example.common.exception.BusinessException;
import com.example.common.user.UserProfileDirectory;
import com.example.pojo.submission.SubmissionFacts;
import com.example.pojo.dto.LeaderboardCellRow;
import com.example.pojo.dto.LeaderboardUserRow;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.enums.ContestPhase;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.ContestStatus;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.pojo.vo.LeaderboardCellVO;
import com.example.pojo.vo.LeaderboardEntryVO;
import com.example.pojo.vo.LeaderboardProblemVO;
import com.example.pojo.vo.LeaderboardVO;
import com.example.pojo.vo.UserPublicProfileVO;
import com.example.contest.mapper.ContestMapper;
import com.example.contest.mapper.LeaderboardMapper;
import com.example.contest.service.LeaderboardService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 单场竞赛榜单服务：只负责取数、按竞赛时间窗过滤、分页与 VO 组装，
 * 全部计分规则交给无状态、无依赖的 {@link LeaderboardScoring}。
 */
@Service
@RequiredArgsConstructor
public class LeaderboardServiceImpl implements LeaderboardService {
    /** 未指定页码大小时的分页默认值。 */
    private static final int DEFAULT_PAGE_SIZE = 50;
    /** 单页参赛者行数上限，避免一次拉取过大响应。 */
    private static final int MAX_PAGE_SIZE = 200;
    /** 榜单题目矩阵形态：完整形态。 */
    private static final String MATRIX_FULL = "FULL";
    /** 榜单题目矩阵形态：题序占位。 */
    private static final String MATRIX_PLACEHOLDER = "PLACEHOLDER";
    /** 空昵称的固定占位名，不含任何用户标识。 */
    private static final String ANONYMOUS_NICKNAME = "选手";
    /** rowToken 的默认密钥；部署时通过 CONTEST_ROW_TOKEN_SECRET 覆盖。 */
    private static final String ROW_TOKEN_SECRET_FALLBACK = "codingstaroj-contest-row-token-v1";
    private static final String ROW_TOKEN_ALGORITHM = "HmacSHA256";
    private static final int ROW_TOKEN_BYTES = 16;

    private static final LeaderboardScoring SCORING = new LeaderboardScoring();

    private final LeaderboardMapper leaderboardMapper;
    private final com.example.common.problem.ProblemCatalogDirectory problemCatalog;
    private final ContestMapper contestMapper;
    private final UserProfileDirectory userProfiles;
    private final com.example.contest.leaderboard.LeaderboardProjectionReader projection;
    private final com.example.contest.coordination.ContestRejudgeBridge rejudge;
    private final com.example.common.problem.ProblemUseDirectory problemUses;
    private final Clock clock;

    @Override
    public LeaderboardVO getLeaderboard(Long contestId, int page, int pageSize) {
        return buildLeaderboard(contestId, page, pageSize, false);
    }

    @Override
    public LeaderboardVO getManagedLeaderboard(Long contestId, int page, int pageSize) {
        return buildLeaderboard(contestId, page, pageSize, true);
    }

    /**
     * @param managed 教师管理侧允许读取 UPCOMING 榜单；CANCELLED 始终 404，因为取消后榜单已下线。
     */
    private LeaderboardVO buildLeaderboard(Long contestId, int page, int pageSize, boolean managed) {
        ContestEntity contest = contestId == null ? null : contestMapper.selectById(contestId);
        ContestStatus status = contest == null ? null : ContestStatus.from(contest.getStatus());
        if (contest == null || status == ContestStatus.DRAFT || status == ContestStatus.CANCELLED) {
            // 草稿与已取消的竞赛榜单均按不存在处理，避免泄露竞赛标题。
            throw new BusinessException(404, "CONTEST_NOT_FOUND");
        }
        // 公开榜单在赛前关闭：响应里的题目矩阵会带出赛题 key、标题、顺序与分值，
        // 绕过竞赛详情的隐藏逻辑。教师管理侧由管理员控制器调用并放行 UPCOMING。
        LocalDateTime now = LocalDateTime.now(clock);
        ContestPhase phase = resolvePhase(contest, now);
        if (!managed && phase == ContestPhase.UPCOMING) {
            throw new BusinessException(404, "CONTEST_NOT_FOUND");
        }

        int normalizedPage = Math.max(page, 1);
        int normalizedPageSize = pageSize <= 0 ? DEFAULT_PAGE_SIZE : Math.min(pageSize, MAX_PAGE_SIZE);

        List<LeaderboardProblemVO> problems = validProblems(leaderboardMapper.selectProblems(contestId));
        var problemIds=problems.stream().map(LeaderboardProblemVO::getProblemId).toList();
        var beforeHandoff=rejudge.states(contestId,problemIds);
        var beforeEvaluation=problemUses.evaluationBarrier(contestId);
        var snapshot = projection.read(new com.example.pojo.submission.LeaderboardEvents.Query(contestId,contest.getStartAt(),contest.getEndAt()));
        List<LeaderboardCellRow> rows = withinContestWindow(snapshot.rows().stream().map(this::scoringRow).toList(),
                contest.getStartAt(), contest.getEndAt());
        List<LeaderboardUserRow> participants = withCurrentProfiles(effectiveParticipants(rows));

        ContestScoringMode scoringMode = ContestScoringMode.from(contest.getScoringMode());
        if (scoringMode == null) scoringMode = ContestScoringMode.ICPC;

        boolean exposeProblemIdentities = managed
                || (phase == ContestPhase.ENDED
                && problemsPublic(contestId)
                && noProblemHiddenByOtherContests(contestId, problems, now));

        if (exposeProblemIdentities) {
            var names = problemCatalog.names(problemIds);
            for (var problem : problems) {
                var name = names.get(problem.getProblemId());
                if (name == null) throw new BusinessException(503, "PROBLEM_FACTS_UNAVAILABLE");
                problem.setProblemKey(name.problemKey());
                problem.setTitle(name.title());
            }
        }

        List<LeaderboardScoring.ScoredEntry> scored = SCORING.score(
                scoringMode,
                contest.getStartAt(),
                problems,
                participants,
                rows
        );
        List<RankedRow> ranked = bindRowTokens(
                scoringMode, contestId, contest.getStartAt(), problems, participants, rows, scored);

        LeaderboardVO leaderboard = new LeaderboardVO();
        leaderboard.setContestId(contest.getId());
        leaderboard.setContestTitle(contest.getTitle());
        leaderboard.setScoringMode(scoringMode);
        leaderboard.setPhase(phase);
        leaderboard.setStartAt(contest.getStartAt());
        leaderboard.setEndAt(contest.getEndAt());
        leaderboard.setPage(normalizedPage);
        leaderboard.setPageSize(normalizedPageSize);
        leaderboard.setTotalParticipants(ranked.size());
        leaderboard.setTotalPages(totalPages(ranked.size(), normalizedPageSize));
        // Stability is only meaningful after the contest ended: while it is running new
        // submissions can still arrive, so the response is never a final result.
        var afterHandoff=rejudge.states(contestId,problemIds);
        var afterEvaluation=problemUses.evaluationBarrier(contestId);
        if (beforeEvaluation==null || afterEvaluation==null) throw new BusinessException(503,"PROBLEM_USE_UNAVAILABLE");
        boolean synchronizing=beforeEvaluation.pending()>0 || afterEvaluation.pending()>0
                || beforeEvaluation.sequence()!=afterEvaluation.sequence()
                || rows.stream().map(LeaderboardCellRow::getProblemId).distinct().anyMatch(problemId -> {
            var before=beforeHandoff.getOrDefault(problemId,com.example.contest.coordination.RejudgeHandoffState.EMPTY);
            var after=afterHandoff.getOrDefault(problemId,com.example.contest.coordination.RejudgeHandoffState.EMPTY);
            return before.pending()>0 || after.pending()>0 || before.issued()!=after.issued();
        });
        var sync=snapshot.sync();
        long rejudgePending=Math.max(beforeEvaluation.pending(),afterEvaluation.pending())+rows.stream()
                .map(LeaderboardCellRow::getProblemId).distinct().mapToLong(problemId ->
                        Math.max(beforeHandoff.getOrDefault(problemId,com.example.contest.coordination.RejudgeHandoffState.EMPTY).pending(),
                        afterHandoff.getOrDefault(problemId,com.example.contest.coordination.RejudgeHandoffState.EMPTY).pending())).sum();
        leaderboard.setSync(new com.example.pojo.vo.LeaderboardSyncVO(sync.status(),sync.generation(),sync.appliedSequence(),sync.sourceSequence(),
                sync.lagEvents(),sync.pendingCount(),rejudgePending,sync.checkedAt(),sync.lastEventAt()));
        leaderboard.setSynchronizing(synchronizing || !snapshot.caughtUp() || !Long.valueOf(0).equals(sync.pendingCount()));
        leaderboard.setStable(phase == ContestPhase.ENDED && snapshot.caughtUp() && Long.valueOf(0).equals(sync.pendingCount()) && !synchronizing);
        leaderboard.setMatrixKind(exposeProblemIdentities ? MATRIX_FULL : MATRIX_PLACEHOLDER);
        leaderboard.setProblems(exposeProblemIdentities
                ? new ArrayList<>(problems)
                : placeholderProblems(problems));
        leaderboard.setEntries(toEntries(
                pageSlice(ranked, normalizedPage, normalizedPageSize),
                exposeProblemIdentities
        ));
        return leaderboard;
    }
    /** 按当前时间推导 UPCOMING / RUNNING / ENDED，口径与竞赛服务保持一致。 */
    private ContestPhase resolvePhase(ContestEntity contest, LocalDateTime now) {
        LocalDateTime startAt = contest.getStartAt();
        LocalDateTime endAt = contest.getEndAt();
        if (startAt == null || now.isBefore(startAt)) return ContestPhase.UPCOMING;
        if (endAt == null || now.isBefore(endAt)) return ContestPhase.RUNNING;
        return ContestPhase.ENDED;
    }

    /** 竞赛题目矩阵由 Mapper 给出，这里只剔除脏数据，保证每行格子数量与题目列表一致。 */
    private List<LeaderboardProblemVO> validProblems(List<LeaderboardProblemVO> problems) {
        if (problems == null || problems.isEmpty()) return List.of();
        return problems.stream()
                .filter(problem -> problem != null && problem.getProblemId() != null)
                .toList();
    }

    /** 只保留竞赛窗口 [startAt, endAt) 内产生的提交，结束时刻本身不计入。 */
    private List<LeaderboardCellRow> withinContestWindow(List<LeaderboardCellRow> rows,
                                                         LocalDateTime startAt,
                                                         LocalDateTime endAt) {
        if (rows == null || rows.isEmpty()) return List.of();
        return rows.stream()
                .filter(row -> row != null && row.getCreatedAt() != null)
                .filter(row -> startAt == null || !row.getCreatedAt().isBefore(startAt))
                .filter(row -> endAt == null || row.getCreatedAt().isBefore(endAt))
                // 提交事实提供方已排除教师试做，且同一版本包含全部待办事实。
                .toList();
    }

    /**
     * 参与者集合必须由同一批窗口内、非教师试做的有效提交派生：
     * 只有状态判完且非 SYSTEM_ERROR 的提交才让用户进入榜单。
     */
    private List<LeaderboardUserRow> effectiveParticipants(List<LeaderboardCellRow> rows) {
        Set<Long> effectiveUserIds = new LinkedHashSet<>();
        for (LeaderboardCellRow row : rows) {
            Long userId = row.getUserId();
            if (userId == null || effectiveUserIds.contains(userId)) continue;
            if (!SubmissionStatus.FINISHED.name().equals(normalize(row.getStatus()))) continue;
            String verdict = normalize(row.getVerdict());
            if (Verdict.PENDING.name().equals(verdict)
                    || Verdict.SYSTEM_ERROR.name().equals(verdict)) continue;
            effectiveUserIds.add(userId);
        }
        if (effectiveUserIds.isEmpty()) return List.of();
        return effectiveUserIds.stream().sorted().map(this::anonymousParticipant).toList();
    }

    private LeaderboardCellRow scoringRow(SubmissionFacts.Summary summary) {
        var row = new LeaderboardCellRow();
        row.setSubmissionId(summary.submissionId());
        row.setUserId(summary.userId());
        row.setProblemId(summary.problemId());
        row.setStatus(summary.status());
        row.setVerdict(summary.verdict());
        row.setScore(summary.score());
        row.setCreatedAt(summary.createdAt());
        return row;
    }

    /** Resolve all display facts before global ranking/pagination; dependency failures propagate. */
    private List<LeaderboardUserRow> withCurrentProfiles(List<LeaderboardUserRow> participants) {
        if (participants.isEmpty()) return List.of();
        Map<Long, UserPublicProfileVO> profiles = userProfiles.findPublicProfiles(
                        participants.stream().map(LeaderboardUserRow::getUserId).toList())
                .profiles().stream().collect(Collectors.toMap(UserPublicProfileVO::userId, Function.identity()));
        return participants.stream().map(participant -> {
            LeaderboardUserRow current = anonymousParticipant(participant.getUserId());
            UserPublicProfileVO profile = profiles.get(participant.getUserId());
            current.setNickname(profile == null ? null : profile.nickname());
            return withSafeNickname(current);
        }).toList();
    }

    private LeaderboardUserRow anonymousParticipant(Long userId) {
        LeaderboardUserRow participant = new LeaderboardUserRow();
        participant.setUserId(userId);
        return participant;
    }

    /** 空昵称回退为固定占位名，绝不携带 userId 等用户标识。 */
    private LeaderboardUserRow withSafeNickname(LeaderboardUserRow participant) {
        LeaderboardUserRow safe = new LeaderboardUserRow();
        safe.setUserId(participant.getUserId());
        String nickname = participant.getNickname();
        safe.setNickname(nickname == null || nickname.isBlank() ? ANONYMOUS_NICKNAME : nickname);
        return safe;
    }

    private String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }
    /**
     * 为每一行绑定稳定的 rowToken。
     *
     * <p>{@link LeaderboardScoring} 只输出成绩。这里对每位参赛者单独计分取得“成绩签名”，
     * 再把签名相同的行与参赛者按出现顺序一一对应；同分同名用户会各自拿到独立 token，
     * 签名与参赛者输入顺序都由数据库读写顺序决定，跨请求稳定。</p>
     */
    private List<RankedRow> bindRowTokens(ContestScoringMode scoringMode,
                                          Long contestId,
                                          LocalDateTime contestStartAt,
                                          List<LeaderboardProblemVO> problems,
                                          List<LeaderboardUserRow> participants,
                                          List<LeaderboardCellRow> rows,
                                          List<LeaderboardScoring.ScoredEntry> scored) {
        Map<String, Deque<String>> tokensBySignature = new LinkedHashMap<>();
        for (LeaderboardUserRow participant : participants) {
            if (participant == null || participant.getUserId() == null) continue;
            List<LeaderboardScoring.ScoredEntry> single = SCORING.score(
                    scoringMode, contestStartAt, problems, List.of(participant), rows);
            if (single.isEmpty()) continue;
            String signature = signatureOf(single.get(0));
            tokensBySignature
                    .computeIfAbsent(signature, ignored -> new ArrayDeque<>())
                    .addLast(rowToken(contestId, participant.getUserId()));
        }
        Map<String, Integer> fallbackUses = new HashMap<>();
        List<RankedRow> ranked = new ArrayList<>(scored.size());
        for (LeaderboardScoring.ScoredEntry entry : scored) {
            String signature = signatureOf(entry);
            Deque<String> tokens = tokensBySignature.get(signature);
            String token = tokens == null || tokens.isEmpty()
                    ? fallbackRowToken(contestId, signature, fallbackUses.merge(signature, 1, Integer::sum))
                    : tokens.removeFirst();
            ranked.add(new RankedRow(entry, token));
        }
        return ranked;
    }

    /** 成绩签名只包含计分结果，不包含 userId、username 或学号。 */
    private String signatureOf(LeaderboardScoring.ScoredEntry entry) {
        StringBuilder signature = new StringBuilder()
                .append(entry.getNickname()).append('|')
                .append(entry.getSolvedCount()).append('|')
                .append(entry.getTotalScore()).append('|')
                .append(entry.getPenaltySeconds()).append('|')
                .append(entry.getLastScoreAt());
        for (LeaderboardScoring.ScoredCell cell : entry.getCells()) {
            signature.append('|')
                    .append(cell.getProblemId()).append(',')
                    .append(cell.isSolved()).append(',')
                    .append(cell.getScore()).append(',')
                    .append(cell.getSolveTimeMinutes()).append(',')
                    .append(cell.getWrongAttempts()).append(',')
                    .append(cell.getLastScoreAt()).append(',')
                    .append(cell.isPending()).append(',')
                    .append(cell.getResult());
        }
        return signature.toString();
    }
    /**
     * 不透明行标识：HMAC-SHA256(contestId:userId) 的截断结果，不含明文标识。
     * 对同一竞赛同一用户稳定，对不同用户（含同分同名）不同。
     */
    private String rowToken(Long contestId, Long userId) {
        return hashToken(contestId + ":" + userId);
    }

    private String fallbackRowToken(Long contestId, String signature, int occurrence) {
        return hashToken(contestId + ":fallback:" + occurrence + ":" + signature);
    }

    private String hashToken(String value) {
        try {
            Mac mac = Mac.getInstance(ROW_TOKEN_ALGORITHM);
            mac.init(new SecretKeySpec(
                    rowTokenSecret().getBytes(StandardCharsets.UTF_8), ROW_TOKEN_ALGORITHM));
            byte[] digest = mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] truncated = new byte[ROW_TOKEN_BYTES];
            System.arraycopy(digest, 0, truncated, 0, ROW_TOKEN_BYTES);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(truncated);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("rowToken 生成失败", ex);
        }
    }

    private String rowTokenSecret() {
        String secret = System.getenv("CONTEST_ROW_TOKEN_SECRET");
        return secret == null || secret.isBlank() ? ROW_TOKEN_SECRET_FALLBACK : secret;
    }

    private boolean problemsPublic(Long contestId) {
        return Boolean.TRUE.equals(leaderboardMapper.selectProblemsPublic(contestId));
    }

    /** 公开榜单只有在 ENDED 且本场已释放、且题目不因其它竞赛隐藏时才返回完整形态。 */
    private boolean noProblemHiddenByOtherContests(Long contestId,
                                                   List<LeaderboardProblemVO> problems,
                                                   LocalDateTime now) {
        if (problems == null || problems.isEmpty()) return true;
        List<Long> problemIds = problems.stream().map(LeaderboardProblemVO::getProblemId).toList();
        if (problemIds.isEmpty()) return true;
        List<Long> hidden = leaderboardMapper.selectProblemsHiddenByOtherContests(contestId, problemIds, now);
        return hidden == null || hidden.isEmpty();
    }

    /** 占位形态只保留题序，不携带 problemId / problemKey / title / score。 */
    private List<LeaderboardProblemVO> placeholderProblems(List<LeaderboardProblemVO> problems) {
        List<LeaderboardProblemVO> placeholders = new ArrayList<>(problems.size());
        for (LeaderboardProblemVO problem : problems) {
            LeaderboardProblemVO placeholder = new LeaderboardProblemVO();
            placeholder.setOrderIndex(problem.getOrderIndex());
            placeholders.add(placeholder);
        }
        return placeholders;
    }

    /** 页码从 1 开始；请求超出末页时返回空列表而不是报错。 */
    private List<RankedRow> pageSlice(List<RankedRow> entries, int page, int pageSize) {
        long fromIndex = (long) (page - 1) * pageSize;
        if (fromIndex >= entries.size()) return List.of();
        int from = (int) fromIndex;
        int to = (int) Math.min(fromIndex + pageSize, entries.size());
        return entries.subList(from, to);
    }

    private int totalPages(int totalParticipants, int pageSize) {
        if (totalParticipants <= 0) return 0;
        return (int) ((totalParticipants + (long) pageSize - 1) / pageSize);
    }

    private List<LeaderboardEntryVO> toEntries(List<RankedRow> ranked, boolean exposeProblemIds) {
        List<LeaderboardEntryVO> entries = new ArrayList<>(ranked.size());
        for (RankedRow row : ranked) {
            entries.add(toEntry(row, exposeProblemIds));
        }
        return entries;
    }

    /** 只输出昵称、成绩与 rowToken，userId / username 一律不出现在响应里。 */
    private LeaderboardEntryVO toEntry(RankedRow row, boolean exposeProblemIds) {
        LeaderboardScoring.ScoredEntry scored = row.entry();
        LeaderboardEntryVO entry = new LeaderboardEntryVO();
        entry.setRank(scored.getRank());
        entry.setRowToken(row.rowToken());
        entry.setNickname(scored.getNickname());
        entry.setSolvedCount(scored.getSolvedCount());
        entry.setTotalScore(scored.getTotalScore());
        entry.setPenaltySeconds(scored.getPenaltySeconds());
        entry.setCells(toCells(scored.getCells(), exposeProblemIds));
        return entry;
    }

    /** 占位矩阵下 cell 也不携带 problemId，仅按与 problems 相同的顺序对齐。 */
    private List<LeaderboardCellVO> toCells(List<LeaderboardScoring.ScoredCell> scoredCells,
                                            boolean exposeProblemIds) {
        List<LeaderboardCellVO> cells = new ArrayList<>(scoredCells.size());
        for (LeaderboardScoring.ScoredCell scored : scoredCells) {
            LeaderboardCellVO cell = new LeaderboardCellVO();
            cell.setProblemId(exposeProblemIds ? scored.getProblemId() : null);
            cell.setResult(scored.getResult());
            cell.setSolved(scored.isSolved());
            cell.setScore(scored.getScore());
            cell.setSolveTimeMinutes(scored.getSolveTimeMinutes());
            cell.setWrongAttempts(scored.getWrongAttempts());
            cell.setLastScoreAt(scored.getLastScoreAt());
            cell.setPending(scored.isPending());
            cells.add(cell);
        }
        return cells;
    }

    /** 一条计分结果及其稳定 rowToken。 */
    private record RankedRow(LeaderboardScoring.ScoredEntry entry, String rowToken) {
    }
}
