package com.example.contest.service.impl;

import com.example.pojo.dto.LeaderboardCellRow;
import com.example.pojo.dto.LeaderboardUserRow;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.pojo.vo.LeaderboardProblemVO;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 榜单计分规则的纯单元测试：不启动 Spring、不访问数据库，直接喂 DTO 行数据。
 */
class LeaderboardScoringTests {
    private static final LocalDateTime START = LocalDateTime.of(2026, 1, 1, 9, 0);

    private static final long PROBLEM_ONE = 1L;
    private static final long PROBLEM_TWO = 2L;

    private final LeaderboardScoring scoring = new LeaderboardScoring();

    @Test
    void icpcCountsWrongAttemptsBeforeFirstAcceptedOnly() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, null, at(10)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, null, at(20)),
                row(3, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(40)),
                row(4, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, null, at(50))
        );

        List<LeaderboardScoring.ScoredEntry> entries = scoreIcpc(problems(100), List.of(user(10L, "甲")), rows);
        LeaderboardScoring.ScoredEntry entry = onlyEntry(entries);
        LeaderboardScoring.ScoredCell cell = cell(entry, PROBLEM_ONE);

        assertThat(cell.isSolved()).isTrue();
        assertThat(cell.getWrongAttempts()).isEqualTo(2);
        // 40 分钟解题用时 + 2 次错误提交 × 20 分钟罚分
        assertThat(cell.getPenaltySeconds()).isEqualTo(40L * 60L + 2 * 20L * 60L);
        assertThat(cell.getSolveTimeMinutes()).isEqualTo(40);
        assertThat(cell.getScore()).isNull();
        assertThat(entry.getSolvedCount()).isEqualTo(1);
        assertThat(entry.getTotalScore()).isEqualTo(1);
        assertThat(entry.getPenaltySeconds()).isEqualTo(40L * 60L + 2 * 20L * 60L);
    }

    @Test
    void icpcIgnoresCompileErrorsAndSystemErrors() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.COMPILE_ERROR, null, at(5)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR, null, at(6)),
                row(3, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.RUNTIME_ERROR, null, at(7)),
                row(4, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(30))
        );

        LeaderboardScoring.ScoredCell cell = cell(onlyEntry(scoreIcpc(problems(100), List.of(user(10L, "甲")), rows)),
                PROBLEM_ONE);

        assertThat(cell.getWrongAttempts()).isEqualTo(1);
        // 30 分钟解题用时 + 1 次错误提交 × 20 分钟罚分；编译错误与系统错误都不参与
        assertThat(cell.getPenaltySeconds()).isEqualTo(30L * 60L + 20L * 60L);
        assertThat(cell.getSolveTimeMinutes()).isEqualTo(30);
    }

    @Test
    void icpcAccumulatesPenaltyOverSolvedProblemsAndIgnoresUnsolvedPenalty() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, null, at(5)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(10)),
                row(3, 10L, PROBLEM_TWO, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, null, at(15)),
                row(4, 10L, PROBLEM_TWO, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(25)),
                row(5, 10L, 3L, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, null, at(30))
        );

        List<LeaderboardProblemVO> problems = List.of(problem(PROBLEM_ONE, 100), problem(PROBLEM_TWO, 100), problem(3L, 100));
        LeaderboardScoring.ScoredEntry entry = onlyEntry(scoreIcpc(problems, List.of(user(10L, "甲")), rows));

        assertThat(entry.getSolvedCount()).isEqualTo(2);
        // 第 1 题：10 分钟 + 1 次错误；第 2 题：25 分钟 + 1 次错误。未通过的题不计。
        assertThat(entry.getPenaltySeconds()).isEqualTo((10L + 25L) * 60L + 2 * 20L * 60L);
        assertThat(cell(entry, PROBLEM_ONE).getSolveTimeMinutes()).isEqualTo(10);
        assertThat(cell(entry, PROBLEM_TWO).getSolveTimeMinutes()).isEqualTo(25);
        assertThat(cell(entry, 3L).isSolved()).isFalse();
    }

    @Test
    void icpcRanksBySolvedCountThenPenalty() {
        List<LeaderboardCellRow> rows = List.of(
                // 甲：解出两题但罚时很高
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, null, at(1)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(60)),
                row(3, 10L, PROBLEM_TWO, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(61)),
                // 乙、丙、丁：都在同一分钟解出一题且没有错误提交，成绩完全相同
                row(4, 20L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(2)),
                row(5, 30L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(2)),
                row(6, 40L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(2))
        );
        List<LeaderboardUserRow> users = List.of(user(30L, "Carol"), user(10L, "Alice"), user(40L, "Dave"), user(20L, "Bob"));

        List<LeaderboardScoring.ScoredEntry> entries = scoreIcpc(problems(100), users, rows);

        assertThat(entries).extracting(LeaderboardScoring.ScoredEntry::getNickname)
                .containsExactly("Alice", "Bob", "Carol", "Dave");
        // 乙、丙、丁都是 1 题、同一时刻通过且无错误提交，罚时完全相同，必须并列第 2。
        assertThat(entries).extracting(LeaderboardScoring.ScoredEntry::getRank)
                .containsExactly(1, 2, 2, 2);
    }

    @Test
    void icpcTiesWhenSolvedCountAndPenaltyAreEqualToEachOther() {
        List<LeaderboardCellRow> rows = List.of(
                // 甲、乙：各解出两题，且都在第 20 分钟首次通过、零罚时，成绩完全相同
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(20)),
                row(2, 10L, PROBLEM_TWO, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(20)),
                row(3, 20L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(20)),
                row(4, 20L, PROBLEM_TWO, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(20)),
                // 丙：只解出一题，排在并列者之后，名次必须跳号
                row(5, 30L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(20))
        );
        List<LeaderboardUserRow> users = List.of(user(30L, "Zoe"), user(20L, "Bob"), user(10L, "Alice"));

        List<LeaderboardScoring.ScoredEntry> entries = scoreIcpc(problems(100), users, rows);

        assertThat(entries).extracting(LeaderboardScoring.ScoredEntry::getNickname)
                .containsExactly("Alice", "Bob", "Zoe");
        assertThat(entries).extracting(LeaderboardScoring.ScoredEntry::getRank)
                .containsExactly(1, 1, 3);
    }

    @Test
    void ioiKeepsBestScoreInsteadOfLastSubmission() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 80L, at(10)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 40L, at(20))
        );

        LeaderboardScoring.ScoredEntry entry = onlyEntry(scoreIoi(problems(100), List.of(user(10L, "甲")), rows));
        LeaderboardScoring.ScoredCell cell = cell(entry, PROBLEM_ONE);

        assertThat(cell.getScore()).isEqualTo(80);
        assertThat(cell.getLastScoreAt()).isEqualTo(at(10));
        assertThat(cell.isSolved()).isFalse();
        assertThat(entry.getTotalScore()).isEqualTo(80);
        assertThat(entry.getSolvedCount()).isZero();
        assertThat(entry.getPenaltySeconds()).isZero();
    }

    @Test
    void ioiBreaksTiesByLastMomentTheBestScoreWasReached() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 50L, at(10)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 70L, at(35)),
                row(3, 20L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 70L, at(25)),
                row(4, 20L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 60L, at(40))
        );
        List<LeaderboardUserRow> users = List.of(user(10L, "Alice"), user(20L, "Bob"));

        List<LeaderboardScoring.ScoredEntry> entries = scoreIoi(problems(100), users, rows);

        assertThat(entries).extracting(LeaderboardScoring.ScoredEntry::getNickname).containsExactly("Bob", "Alice");
        assertThat(entries.get(0).getLastScoreAt()).isEqualTo(at(25));
        assertThat(entries.get(1).getLastScoreAt()).isEqualTo(at(35));
    }

    @Test
    void ioiSumsBestScoresPerProblemAndBreaksTiesByTheLatestScoreMoment() {
        List<LeaderboardCellRow> rows = List.of(
                // Alice：第一题满分在 10，第二题只有 0 分（0 分不刷新时代）
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 100L, at(10)),
                row(2, 10L, PROBLEM_TWO, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 0L, at(90)),
                // Bob：第二题满分在 20，第一题只有 0 分（0 分不刷新时代）
                row(3, 20L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 0L, at(5)),
                row(4, 20L, PROBLEM_TWO, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 100L, at(20))
        );
        List<LeaderboardUserRow> users = List.of(user(10L, "Alice"), user(20L, "Bob"));

        List<LeaderboardScoring.ScoredEntry> entries = scoreIoi(problems(100), users, rows);

        LeaderboardScoring.ScoredEntry bob = entry(entries, "Bob");
        LeaderboardScoring.ScoredEntry alice = entry(entries, "Alice");
        assertThat(bob.getTotalScore()).isEqualTo(100);
        assertThat(bob.getSolvedCount()).isEqualTo(1);
        assertThat(bob.getLastScoreAt()).isEqualTo(at(20));
        assertThat(alice.getTotalScore()).isEqualTo(100);
        assertThat(alice.getLastScoreAt()).isEqualTo(at(10));
        assertThat(entries).extracting(LeaderboardScoring.ScoredEntry::getNickname)
                .containsExactly("Alice", "Bob");
        assertThat(entries).extracting(LeaderboardScoring.ScoredEntry::getRank).containsExactly(1, 2);
    }
    @Test
    void ioiUsesCompetitionRankingForTies() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 100L, at(10)),
                row(2, 20L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 50L, at(30)),
                row(3, 30L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 50L, at(30)),
                row(4, 40L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 0L, at(5))
        );
        List<LeaderboardUserRow> users = List.of(user(40L, "Dave"), user(30L, "Carol"), user(20L, "Bob"), user(10L, "Alice"));

        List<LeaderboardScoring.ScoredEntry> entries = scoreIoi(problems(100), users, rows);

        assertThat(entries).extracting(LeaderboardScoring.ScoredEntry::getNickname)
                .containsExactly("Alice", "Bob", "Carol", "Dave");
        assertThat(entries).extracting(LeaderboardScoring.ScoredEntry::getRank)
                .containsExactly(1, 2, 2, 4);
    }

    @Test
    void ioiTreatsNullScoreAsZeroWithoutOverwritingBest() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 100L, at(10)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, null, at(20))
        );

        LeaderboardScoring.ScoredCell cell = cell(onlyEntry(scoreIoi(problems(100), List.of(user(10L, "甲")), rows)),
                PROBLEM_ONE);

        assertThat(cell.getScore()).isEqualTo(100);
        assertThat(cell.getLastScoreAt()).isEqualTo(at(10));
        assertThat(cell.isSolved()).isTrue();
    }

    @Test
    void judgingSubmissionMarksCellPendingWithoutAddingScore() {
        List<LeaderboardCellRow> icpcRows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.RUNNING, Verdict.PENDING, null, at(5)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(10))
        );

        LeaderboardScoring.ScoredCell icpcCell = cell(
                onlyEntry(scoreIcpc(problems(100), List.of(user(10L, "甲")), icpcRows)), PROBLEM_ONE);

        assertThat(icpcCell.isPending()).isTrue();
        assertThat(icpcCell.getWrongAttempts()).isZero();
        // 判题中的提交不产生错误罚分，但已通过的首次 AC 仍计入 10 分钟解题用时。
        assertThat(icpcCell.getPenaltySeconds()).isEqualTo(10L * 60L);

        List<LeaderboardCellRow> ioiRows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.QUEUED, Verdict.PENDING, 90L, at(5)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 40L, at(6))
        );

        LeaderboardScoring.ScoredCell ioiCell = cell(
                onlyEntry(scoreIoi(problems(100), List.of(user(10L, "甲")), ioiRows)), PROBLEM_ONE);

        assertThat(ioiCell.isPending()).isTrue();
        assertThat(ioiCell.getScore()).isEqualTo(40);
        assertThat(ioiCell.getLastScoreAt()).isEqualTo(at(6));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value=SubmissionStatus.class,names={"WAITING_REJUDGE","WAITING_DISPATCH","RETRY_PENDING","QUEUED","COMPILING","RUNNING"})
    void pendingCellDoesNotAffectOtherParticipants(SubmissionStatus status) {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, status, Verdict.PENDING, null, at(5)),
                row(2, 20L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(5))
        );

        List<LeaderboardScoring.ScoredEntry> entries = scoreIcpc(
                problems(100), List.of(user(10L, "Alice"), user(20L, "Bob")), rows);

        LeaderboardScoring.ScoredEntry pendingOwner = entry(entries, "Alice");
        LeaderboardScoring.ScoredEntry other = entry(entries, "Bob");
        assertThat(cell(pendingOwner, PROBLEM_ONE).isPending()).isTrue();
        assertThat(cell(other, PROBLEM_ONE).isPending()).isFalse();
        assertThat(cell(other, PROBLEM_ONE).isSolved()).isTrue();
    }

    @Test
    void untouchedProblemsStillReturnAnEmptyCell() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(10))
        );

        LeaderboardScoring.ScoredEntry entry = onlyEntry(
                scoreIcpc(problems(100), List.of(user(10L, "甲")), rows));
        LeaderboardScoring.ScoredCell untouched = cell(entry, PROBLEM_TWO);

        assertThat(entry.getCells()).hasSize(2);
        assertThat(untouched.getProblemId()).isEqualTo(PROBLEM_TWO);
        assertThat(untouched.isSolved()).isFalse();
        assertThat(untouched.getScore()).isNull();
        assertThat(untouched.getSolveTimeMinutes()).isNull();
        assertThat(untouched.getWrongAttempts()).isZero();
        assertThat(untouched.getLastScoreAt()).isNull();
        assertThat(untouched.isPending()).isFalse();
    }

    @Test
    void icpcPenaltyIncludesSolveTimeEvenWithoutWrongAttempts() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(40)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(55))
        );

        LeaderboardScoring.ScoredCell cell = cell(
                onlyEntry(scoreIcpc(problems(100), List.of(user(10L, "甲")), rows)), PROBLEM_ONE);

        assertThat(cell.getResult()).isEqualTo("SOLVED");
        assertThat(cell.getWrongAttempts()).isZero();
        assertThat(cell.getPenaltySeconds()).isEqualTo(40L * 60L);
        assertThat(cell.getSolveTimeMinutes()).isEqualTo(40);
    }

    @Test
    void icpcSameCreatedAtBreaksOrderBySubmissionId() {
        LocalDateTime sameMoment = at(10);
        List<LeaderboardCellRow> rows = List.of(
                row(20, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, sameMoment),
                row(10, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, null, sameMoment)
        );

        LeaderboardScoring.ScoredCell cell = cell(
                onlyEntry(scoreIcpc(problems(100), List.of(user(10L, "甲")), rows)), PROBLEM_ONE);

        assertThat(cell.isSolved()).isTrue();
        assertThat(cell.getWrongAttempts()).isEqualTo(1);
        assertThat(cell.getPenaltySeconds()).isEqualTo(10L * 60L + 20L * 60L);
    }

    @Test
    void icpcOnlyFinishedEligibleVerdictsCountAsWrongAttempts() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.RUNNING, Verdict.WRONG_ANSWER, null, at(1)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FAILED, Verdict.WRONG_ANSWER, null, at(2)),
                row(3, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.PENDING, null, at(3)),
                row(4, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.COMPILE_ERROR, null, at(4)),
                row(5, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.SYSTEM_ERROR, null, at(5)),
                row(6, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(10))
        );

        LeaderboardScoring.ScoredCell cell = cell(
                onlyEntry(scoreIcpc(problems(100), List.of(user(10L, "甲")), rows)), PROBLEM_ONE);

        assertThat(cell.getResult()).isEqualTo("SOLVED");
        assertThat(cell.isPending()).isTrue();
        assertThat(cell.getWrongAttempts()).isZero();
        assertThat(cell.getPenaltySeconds()).isEqualTo(10L * 60L);
    }

    @Test
    void icpcCompileErrorOnlyCellIsNotSubmitted() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.COMPILE_ERROR, null, at(5))
        );

        LeaderboardScoring.ScoredCell cell = cell(
                onlyEntry(scoreIcpc(problems(100), List.of(user(10L, "甲")), rows)), PROBLEM_ONE);

        assertThat(cell.getResult()).isEqualTo("NOT_SUBMITTED");
        assertThat(cell.isSolved()).isFalse();
        assertThat(cell.isPending()).isFalse();
        assertThat(cell.getWrongAttempts()).isZero();
        assertThat(cell.getPenaltySeconds()).isZero();
    }

    @Test
    void icpcSystemErrorWithoutAcceptanceIsJudgeFailed() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR, 0L, at(5))
        );

        LeaderboardScoring.ScoredCell cell = cell(
                onlyEntry(scoreIcpc(problems(100), List.of(user(10L, "甲")), rows)), PROBLEM_ONE);

        assertThat(cell.getResult()).isEqualTo("JUDGE_FAILED");
        assertThat(cell.getWrongAttempts()).isZero();
        assertThat(cell.getPenaltySeconds()).isZero();
    }

    @Test
    void icpcWrongAnswerWithoutAcceptanceIsWrongAttempts() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, null, at(5))
        );

        LeaderboardScoring.ScoredCell cell = cell(
                onlyEntry(scoreIcpc(problems(100), List.of(user(10L, "甲")), rows)), PROBLEM_ONE);

        assertThat(cell.getResult()).isEqualTo("WRONG_ATTEMPTS");
        assertThat(cell.getWrongAttempts()).isEqualTo(1);
        assertThat(cell.getPenaltySeconds()).isZero();
    }

    @Test
    void icpcSolvedBeatsSystemErrorForResult() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(10)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR, 0L, at(20))
        );

        LeaderboardScoring.ScoredCell cell = cell(
                onlyEntry(scoreIcpc(problems(100), List.of(user(10L, "甲")), rows)), PROBLEM_ONE);

        assertThat(cell.getResult()).isEqualTo("SOLVED");
        assertThat(cell.isSolved()).isTrue();
    }
    @Test
    void ioiTieBreakOnlyRefreshesOnStrictImprovement() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 60L, at(10)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 60L, at(20)),
                row(3, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 40L, at(30)),
                row(4, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 80L, at(40))
        );

        LeaderboardScoring.ScoredCell cell = cell(
                onlyEntry(scoreIoi(problems(100), List.of(user(10L, "甲")), rows)), PROBLEM_ONE);

        assertThat(cell.getScore()).isEqualTo(80);
        assertThat(cell.getLastScoreAt()).isEqualTo(at(40));
    }

    @Test
    void ioiZeroScoresNeverRefreshTieBreak() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 0L, at(10)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 0L, at(20))
        );

        LeaderboardScoring.ScoredCell cell = cell(
                onlyEntry(scoreIoi(problems(100), List.of(user(10L, "甲")), rows)), PROBLEM_ONE);

        assertThat(cell.getScore()).isZero();
        assertThat(cell.getLastScoreAt()).isNull();
        assertThat(cell.getResult()).isEqualTo("WRONG_ATTEMPTS");
    }

    @Test
    void ioiNullTieBreakSortsAfterNonNullAndTwoNullsTie() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 20L, at(10)),
                row(2, 20L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 0L, at(20)),
                row(3, 30L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 0L, at(30))
        );
        List<LeaderboardUserRow> users = List.of(user(10L, "Alice"), user(20L, "Bob"), user(30L, "Carol"));

        List<LeaderboardScoring.ScoredEntry> entries = scoreIoi(problems(100), users, rows);

        assertThat(entries).extracting(LeaderboardScoring.ScoredEntry::getNickname)
                .containsExactly("Alice", "Bob", "Carol");
        assertThat(entries).extracting(LeaderboardScoring.ScoredEntry::getRank).containsExactly(1, 2, 2);
    }

    @Test
    void ioiCellsExposeResultAndPendingIndependently() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.WRONG_ANSWER, 100L, at(10)),
                row(2, 10L, PROBLEM_ONE, SubmissionStatus.RUNNING, Verdict.PENDING, null, at(20))
        );

        LeaderboardScoring.ScoredCell cell = cell(
                onlyEntry(scoreIoi(problems(100), List.of(user(10L, "甲")), rows)), PROBLEM_ONE);

        assertThat(cell.getResult()).isEqualTo("SOLVED");
        assertThat(cell.isPending()).isTrue();
        assertThat(cell.isSolved()).isTrue();
    }

    @Test
    void ioiPendingOnlyCellIsNotSubmittedWithPendingFlag() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 10L, PROBLEM_ONE, SubmissionStatus.QUEUED, Verdict.PENDING, null, at(10))
        );

        LeaderboardScoring.ScoredCell cell = cell(
                onlyEntry(scoreIoi(problems(100), List.of(user(10L, "甲")), rows)), PROBLEM_ONE);

        assertThat(cell.getResult()).isEqualTo("NOT_SUBMITTED");
        assertThat(cell.isPending()).isTrue();
        assertThat(cell.isSolved()).isFalse();
    }
    @Test
    void blankNicknameFallsBackToFixedPlaceholderWithoutUserId() {
        List<LeaderboardCellRow> rows = List.of(
                row(1, 987654321L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, at(10))
        );

        LeaderboardScoring.ScoredEntry entry = onlyEntry(
                scoreIcpc(problems(100), List.of(user(987654321L, "   ")), rows));

        assertThat(entry.getNickname()).isEqualTo("选手");
        assertThat(entry.getNickname()).doesNotContain("987654321");
    }
    private List<LeaderboardScoring.ScoredEntry> scoreIcpc(List<LeaderboardProblemVO> problems,
                                                           List<LeaderboardUserRow> users,
                                                           List<LeaderboardCellRow> rows) {
        return scoring.score(ContestScoringMode.ICPC, START, problems, users, rows);
    }

    private List<LeaderboardScoring.ScoredEntry> scoreIoi(List<LeaderboardProblemVO> problems,
                                                          List<LeaderboardUserRow> users,
                                                          List<LeaderboardCellRow> rows) {
        return scoring.score(ContestScoringMode.IOI, START, problems, users, rows);
    }

    private LeaderboardScoring.ScoredEntry onlyEntry(List<LeaderboardScoring.ScoredEntry> entries) {
        assertThat(entries).hasSize(1);
        return entries.get(0);
    }

    private LeaderboardScoring.ScoredEntry entry(List<LeaderboardScoring.ScoredEntry> entries, String nickname) {
        return entries.stream()
                .filter(candidate -> nickname.equals(candidate.getNickname()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("leaderboard entry not found: " + nickname));
    }

    private LeaderboardScoring.ScoredCell cell(LeaderboardScoring.ScoredEntry entry, long problemId) {
        return entry.getCells().stream()
                .filter(candidate -> Long.valueOf(problemId).equals(candidate.getProblemId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("cell not found: " + problemId));
    }

    private List<LeaderboardProblemVO> problems(int score) {
        return List.of(problem(PROBLEM_ONE, score), problem(PROBLEM_TWO, score));
    }

    private LeaderboardProblemVO problem(long problemId, int score) {
        LeaderboardProblemVO problem = new LeaderboardProblemVO();
        problem.setProblemId(problemId);
        problem.setProblemKey("p-" + problemId);
        problem.setTitle("题目 " + problemId);
        problem.setOrderIndex((int) problemId);
        problem.setScore(score);
        return problem;
    }

    private LeaderboardUserRow user(long userId, String nickname) {
        LeaderboardUserRow user = new LeaderboardUserRow();
        user.setUserId(userId);
        user.setNickname(nickname);
        return user;
    }

    private LeaderboardCellRow row(long submissionId,
                                   long userId,
                                   long problemId,
                                   SubmissionStatus status,
                                   Verdict verdict,
                                   Long score,
                                   LocalDateTime createdAt) {
        LeaderboardCellRow row = new LeaderboardCellRow();
        row.setSubmissionId(submissionId);
        row.setUserId(userId);
        row.setProblemId(problemId);
        row.setStatus(status.name());
        row.setVerdict(verdict.name());
        row.setScore(score);
        row.setCreatedAt(createdAt);
        return row;
    }

    private LocalDateTime at(int minute) {
        return START.plusMinutes(minute);
    }
}
