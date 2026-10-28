package com.example.contest.service.impl;

import com.example.pojo.dto.LeaderboardCellRow;
import com.example.pojo.dto.LeaderboardUserRow;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.pojo.vo.LeaderboardProblemVO;
import lombok.Getter;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 竞赛榜单计分器：只接收已按竞赛时间窗过滤的提交行，不依赖 Spring 与数据库，
 * 便于单元测试覆盖 ICPC 罚时与 IOI 最高分规则。
 */
public class LeaderboardScoring {
    /** ICPC 首次 AC 前每次错误提交的罚时（20 分钟）。 */
    public static final long WRONG_ATTEMPT_PENALTY_SECONDS = 20L * 60L;

    /** 格子结果态：已通过。 */
    public static final String RESULT_SOLVED = "SOLVED";
    /** 格子结果态：有计罚口径的错误次数。 */
    public static final String RESULT_WRONG_ATTEMPTS = "WRONG_ATTEMPTS";
    /** 格子结果态：未提交。 */
    public static final String RESULT_NOT_SUBMITTED = "NOT_SUBMITTED";
    /** 格子结果态：判题失败。 */
    public static final String RESULT_JUDGE_FAILED = "JUDGE_FAILED";

    private static final Comparator<LeaderboardCellRow> CHRONOLOGICAL_ORDER =
            Comparator.comparing(LeaderboardCellRow::getCreatedAt,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(LeaderboardCellRow::getSubmissionId,
                            Comparator.nullsLast(Comparator.naturalOrder()));

    private static final Comparator<String> NICKNAME_ORDER =
            Comparator.nullsFirst(Comparator.naturalOrder());

    /**
     * 对全部参赛者计分并给出全局名次，返回顺序即最终上榜顺序。
     *
     * @param mode           竞赛赛制
     * @param contestStartAt 竞赛开始时间，用于计算首次 AC 用时
     * @param problems       竞赛题目矩阵，决定每行格子的顺序与数量
     * @param participants   至少产生过一次竞赛提交的参赛者
     * @param submissions    已由服务层按竞赛时间窗过滤的提交行
     */
    public List<ScoredEntry> score(ContestScoringMode mode,
                                   LocalDateTime contestStartAt,
                                   List<LeaderboardProblemVO> problems,
                                   List<LeaderboardUserRow> participants,
                                   List<LeaderboardCellRow> submissions) {
        ContestScoringMode scoringMode = mode == null ? ContestScoringMode.ICPC : mode;
        List<LeaderboardProblemVO> problemList = problems == null ? List.of() : problems;
        List<LeaderboardUserRow> participantList = participants == null ? List.of() : participants;

        Map<Long, LeaderboardProblemVO> problemById = new LinkedHashMap<>();
        for (LeaderboardProblemVO problem : problemList) {
            if (problem != null && problem.getProblemId() != null) {
                problemById.putIfAbsent(problem.getProblemId(), problem);
            }
        }

        Map<Long, Map<Long, List<LeaderboardCellRow>>> rowsByUser =
                groupSubmissions(submissions, problemById);
        List<ScoredEntry> entries = new ArrayList<>();
        for (LeaderboardUserRow participant : participantList) {
            if (participant == null || participant.getUserId() == null) continue;
            Map<Long, List<LeaderboardCellRow>> rowsByProblem =
                    rowsByUser.getOrDefault(participant.getUserId(), Map.of());
            entries.add(buildEntry(scoringMode, contestStartAt, problemList, participant, rowsByProblem));
        }

        rank(scoringMode, entries);
        return entries;
    }

    private Map<Long, Map<Long, List<LeaderboardCellRow>>> groupSubmissions(
            List<LeaderboardCellRow> submissions,
            Map<Long, LeaderboardProblemVO> problemById) {
        Map<Long, Map<Long, List<LeaderboardCellRow>>> rowsByUser = new HashMap<>();
        if (submissions == null) return rowsByUser;
        for (LeaderboardCellRow row : submissions) {
            if (row == null || row.getUserId() == null || row.getProblemId() == null) continue;
            if (!problemById.containsKey(row.getProblemId())) continue;
            rowsByUser.computeIfAbsent(row.getUserId(), ignored -> new HashMap<>())
                    .computeIfAbsent(row.getProblemId(), ignored -> new ArrayList<>())
                    .add(row);
        }
        return rowsByUser;
    }

    private ScoredEntry buildEntry(ContestScoringMode mode,
                                   LocalDateTime contestStartAt,
                                   List<LeaderboardProblemVO> problems,
                                   LeaderboardUserRow participant,
                                   Map<Long, List<LeaderboardCellRow>> rowsByProblem) {
        List<ScoredCell> cells = new ArrayList<>(problems.size());
        int solvedCount = 0;
        long totalScore = 0L;
        long penaltySeconds = 0L;
        LocalDateTime lastScoreAt = null;
        for (LeaderboardProblemVO problem : problems) {
            if (problem == null || problem.getProblemId() == null) continue;
            List<LeaderboardCellRow> rows = rowsByProblem.getOrDefault(problem.getProblemId(), List.of());
            ScoredCell cell = mode == ContestScoringMode.IOI
                    ? scoreIoiCell(problem, rows)
                    : scoreIcpcCell(contestStartAt, problem.getProblemId(), rows);
            cells.add(cell);
            if (cell.isSolved()) solvedCount++;
            if (mode == ContestScoringMode.IOI) {
                totalScore += cell.getScore() == null ? 0L : cell.getScore().longValue();
                lastScoreAt = laterOf(lastScoreAt, cell.getLastScoreAt());
            } else {
                penaltySeconds += cell.getPenaltySeconds();
            }
        }
        int entryScore = mode == ContestScoringMode.IOI
                ? (int) Math.min(totalScore, Integer.MAX_VALUE)
                : solvedCount;
        return new ScoredEntry(nicknameOf(participant), solvedCount, entryScore,
                penaltySeconds, lastScoreAt, cells);
    }

    /**
     * ICPC 单题格子：首次 AC 之前每次错误提交固定罚 20 分钟，AC 之后不再影响罚时；
     * 标准 ICPC 口径下该题罚时还包含从竞赛开始到首次 AC 的解题用时。
     */
    private ScoredCell scoreIcpcCell(LocalDateTime contestStartAt,
                                     Long problemId,
                                     List<LeaderboardCellRow> rows) {
        boolean solved = false;
        boolean pending = false;
        boolean judgeFailed = false;
        int wrongAttempts = 0;
        Integer solveTimeMinutes = null;
        long solveTimeSeconds = 0L;
        for (LeaderboardCellRow row : chronological(rows)) {
            if (isPending(row)) {
                pending = true;
                continue;
            }
            if (isAccepted(row)) {
                if (!solved) {
                    solved = true;
                    solveTimeSeconds = secondsSinceStart(contestStartAt, row.getCreatedAt());
                    solveTimeMinutes = (int) Math.min(solveTimeSeconds / 60L, Integer.MAX_VALUE);
                }
                continue;
            }
            if (isJudgeFailed(row)) {
                judgeFailed = true;
                continue;
            }
            if (solved || !isPenaltyAttempt(row)) continue;
            wrongAttempts++;
        }
        long penaltySeconds = solved
                ? solveTimeSeconds + wrongAttempts * WRONG_ATTEMPT_PENALTY_SECONDS
                : 0L;
        String result = deriveResult(solved, judgeFailed, wrongAttempts);
        return new ScoredCell(problemId, solved, null, solveTimeMinutes, wrongAttempts,
                penaltySeconds, null, pending, result);
    }

    /**
     * IOI 单题格子：取历史最高分，并记录最后一次取得该分数的提交时间。
     * score 为 null 的提交按 0 分处理，但不覆盖已有最高分、也不刷新 lastScoreAt。
     */
    private ScoredCell scoreIoiCell(LeaderboardProblemVO problem, List<LeaderboardCellRow> rows) {
        boolean pending = false;
        long bestScore = 0L;
        LocalDateTime lastScoreAt = null;
        for (LeaderboardCellRow row : chronological(rows)) {
            if (isPending(row)) {
                pending = true;
                continue;
            }
            Long score = row.getScore();
            if (score == null) continue;
            long value = Math.max(score, 0L);
            if (value > bestScore) {
                bestScore = value;
                lastScoreAt = row.getCreatedAt();
            }
        }
        long problemScore = problem.getScore() == null ? 0L : problem.getScore().longValue();
        long fullScore = problemScore > 0 ? problemScore : 100L;
        boolean solved = bestScore == fullScore;
        boolean judgeFailed = rows.stream().anyMatch(row -> !isPending(row) && isJudgeFailed(row));
        int wrongAttempts = (int) rows.stream()
                .filter(row -> !isPending(row) && isPenaltyAttempt(row))
                .count();
        String result = deriveResult(solved, judgeFailed, wrongAttempts);
        return new ScoredCell(problem.getProblemId(), solved, (int) bestScore, null, wrongAttempts, 0L,
                lastScoreAt, pending, result);
    }

    private String deriveResult(boolean solved, boolean judgeFailed, int wrongAttempts) {
        if (solved) return RESULT_SOLVED;
        if (judgeFailed) return RESULT_JUDGE_FAILED;
        if (wrongAttempts > 0) return RESULT_WRONG_ATTEMPTS;
        return RESULT_NOT_SUBMITTED;
    }

    private void rank(ContestScoringMode mode, List<ScoredEntry> entries) {
        if (mode == ContestScoringMode.IOI) {
            entries.sort(Comparator.comparingInt(ScoredEntry::getTotalScore).reversed()
                    .thenComparing(ScoredEntry::getLastScoreAt,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(ScoredEntry::getNickname, NICKNAME_ORDER));
            int rank = 0;
            for (int i = 0; i < entries.size(); i++) {
                ScoredEntry current = entries.get(i);
                if (i == 0 || !sameRankKey(entries.get(i - 1), current)) {
                    rank = i + 1;
                }
                current.rank = rank;
            }
            return;
        }
        // 昵称只用于同成绩时的展示顺序稳定，不参与并列判定。
        entries.sort(Comparator.comparingInt(ScoredEntry::getSolvedCount).reversed()
                .thenComparingLong(ScoredEntry::getPenaltySeconds)
                .thenComparing(ScoredEntry::getNickname, NICKNAME_ORDER));
        int rank = 0;
        for (int i = 0; i < entries.size(); i++) {
            ScoredEntry current = entries.get(i);
            if (i == 0 || !sameIcpcRankKey(entries.get(i - 1), current)) {
                rank = i + 1;
            }
            current.rank = rank;
        }
    }

    /** IOI 并列只由总分与最后得分时刻决定，nickname 仅用于展示顺序。 */
    private boolean sameRankKey(ScoredEntry left, ScoredEntry right) {
        return left.totalScore == right.totalScore
                && Objects.equals(left.lastScoreAt, right.lastScoreAt);
    }

    /** ICPC 并列只由过题数与罚时决定，昵称仅用于展示顺序。 */
    private boolean sameIcpcRankKey(ScoredEntry left, ScoredEntry right) {
        return left.solvedCount == right.solvedCount
                && left.penaltySeconds == right.penaltySeconds;
    }

    private List<LeaderboardCellRow> chronological(List<LeaderboardCellRow> rows) {
        if (rows == null || rows.isEmpty()) return List.of();
        return rows.stream().sorted(CHRONOLOGICAL_ORDER).toList();
    }

    private boolean isPending(LeaderboardCellRow row) {
        String status = normalize(row.getStatus());
        return SubmissionStatus.WAITING_REJUDGE.name().equals(status)
                || SubmissionStatus.WAITING_DISPATCH.name().equals(status)
                || SubmissionStatus.RETRY_PENDING.name().equals(status)
                || SubmissionStatus.QUEUED.name().equals(status)
                || SubmissionStatus.COMPILING.name().equals(status)
                || SubmissionStatus.RUNNING.name().equals(status);
    }

    private boolean isVerdict(LeaderboardCellRow row, Verdict verdict) {
        return verdict.name().equals(normalize(row.getVerdict()));
    }

    /** 判题失败：落库状态为 FAILED，或结果为 SYSTEM_ERROR。 */
    private boolean isJudgeFailed(LeaderboardCellRow row) {
        return SubmissionStatus.FAILED.name().equals(normalize(row.getStatus()))
                || isVerdict(row, Verdict.SYSTEM_ERROR);
    }

    /** 通过提交必须是已判完且结果为 ACCEPTED。 */
    private boolean isAccepted(LeaderboardCellRow row) {
        return SubmissionStatus.FINISHED.name().equals(normalize(row.getStatus()))
                && isVerdict(row, Verdict.ACCEPTED);
    }

    /**
     * 有效错误提交：已判完、结果非通过，且不属于 PENDING / COMPILE_ERROR / SYSTEM_ERROR。
     * TLE、RE、WA 等已判完的非通过结果都计入 ICPC 罚时与错误次数。
     */
    private boolean isPenaltyAttempt(LeaderboardCellRow row) {
        if (!SubmissionStatus.FINISHED.name().equals(normalize(row.getStatus()))) return false;
        String verdict = normalize(row.getVerdict());
        if (verdict == null) return false;
        return !Verdict.ACCEPTED.name().equals(verdict)
                && !Verdict.PENDING.name().equals(verdict)
                && !Verdict.COMPILE_ERROR.name().equals(verdict)
                && !Verdict.SYSTEM_ERROR.name().equals(verdict);
    }

    private String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    /** 从竞赛开始到某一时刻经过的秒数；时刻缺失或早于开始时间时按 0 处理。 */
    private long secondsSinceStart(LocalDateTime contestStartAt, LocalDateTime moment) {
        if (contestStartAt == null || moment == null) return 0L;
        return Math.max(Duration.between(contestStartAt, moment).getSeconds(), 0L);
    }

    private LocalDateTime laterOf(LocalDateTime left, LocalDateTime right) {
        if (left == null) return right;
        if (right == null) return left;
        return right.isAfter(left) ? right : left;
    }

    /**
     * 空昵称回退为固定占位名。绝不拼接 userId：昵称回退不能成为用户标识的旁路，
     * 否则匿名榜单可被反推身份、也无法满足"同名同分用户仅靠 rowToken 区分"的要求。
     */
    private String nicknameOf(LeaderboardUserRow participant) {
        String nickname = participant.getNickname();
        if (nickname != null && !nickname.isBlank()) return nickname;
        return "选手";
    }

    /** 一个参赛者的完整计分结果，含全局名次与全部题目的格子。 */
    @Getter
    public static final class ScoredEntry {
        private final String nickname;
        private final int solvedCount;
        private final int totalScore;
        private final long penaltySeconds;
        /** IOI 并列判定使用的最后一次得分时刻（各题格子的最晚值）。 */
        private final LocalDateTime lastScoreAt;
        private final List<ScoredCell> cells;
        private int rank;

        ScoredEntry(String nickname,
                    int solvedCount,
                    int totalScore,
                    long penaltySeconds,
                    LocalDateTime lastScoreAt,
                    List<ScoredCell> cells) {
            this.nickname = nickname;
            this.solvedCount = solvedCount;
            this.totalScore = totalScore;
            this.penaltySeconds = penaltySeconds;
            this.lastScoreAt = lastScoreAt;
            this.cells = List.copyOf(cells);
        }
    }

    /** 单个参赛者乘单道题的计分格子；ICPC 的 score 为 null，IOI 的 solveTimeMinutes 为 null。 */
    @Getter
    public static final class ScoredCell {
        private final Long problemId;
        private final boolean solved;
        private final Integer score;
        private final Integer solveTimeMinutes;
        private final int wrongAttempts;
        private final long penaltySeconds;
        private final LocalDateTime lastScoreAt;
        private final boolean pending;
        /** 4 个互斥结果态之一：SOLVED / WRONG_ATTEMPTS / NOT_SUBMITTED / JUDGE_FAILED。 */
        private final String result;

        ScoredCell(Long problemId,
                   boolean solved,
                   Integer score,
                   Integer solveTimeMinutes,
                   int wrongAttempts,
                   long penaltySeconds,
                   LocalDateTime lastScoreAt,
                   boolean pending,
                   String result) {
            this.problemId = problemId;
            this.solved = solved;
            this.score = score;
            this.solveTimeMinutes = solveTimeMinutes;
            this.wrongAttempts = wrongAttempts;
            this.penaltySeconds = penaltySeconds;
            this.lastScoreAt = lastScoreAt;
            this.pending = pending;
            this.result = result;
        }
    }
}
