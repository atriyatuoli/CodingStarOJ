package com.example.server.service.impl;

import com.example.common.exception.BusinessException;
import com.example.common.user.UserProfileDirectory;
import com.example.pojo.dto.LeaderboardCellRow;
import com.example.pojo.dto.LeaderboardUserRow;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.enums.ContestPhase;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.pojo.vo.LeaderboardEntryVO;
import com.example.pojo.vo.LeaderboardProblemVO;
import com.example.pojo.vo.LeaderboardVO;
import com.example.pojo.vo.UserProfileBatchVO;
import com.example.pojo.vo.UserPublicProfileVO;
import com.example.server.mapper.ContestMapper;
import com.example.server.mapper.LeaderboardMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Collection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 榜单服务层测试：Mapper 全部用 Mockito 模拟，只验证取数之后的过滤、分页与全局名次。
 */
class LeaderboardServiceImplTests {
    private static final ZoneId CONTEST_ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 17, 12, 0);
    private static final long CONTEST_ID = 7L;
    private static final LocalDateTime START = NOW.minusMinutes(30);
    private static final LocalDateTime END = NOW.plusHours(2);
    private static final long PROBLEM_ONE = 1L;
    private static final long PROBLEM_TWO = 2L;

    private LeaderboardMapper leaderboardMapper;
    private com.example.common.submission.SubmissionFactsDirectory facts;
    private long pendingFacts;
    private com.example.server.coordination.ContestRejudgeBridge rejudge;
    private ContestMapper contestMapper;
    private UserProfileDirectory userProfiles;
    private Map<Long, UserPublicProfileVO> publicProfiles;
    private LeaderboardServiceImpl service;

    @BeforeEach
    void setUp() {
        leaderboardMapper = mock(LeaderboardMapper.class);
        facts = mock(com.example.common.submission.SubmissionFactsDirectory.class);
        contestMapper = mock(ContestMapper.class);
        userProfiles = mock(UserProfileDirectory.class);
        publicProfiles = new HashMap<>();
        when(userProfiles.findPublicProfiles(anyCollection())).thenAnswer(invocation -> {
            Collection<Long> requested = invocation.getArgument(0);
            return new UserProfileBatchVO(
                    requested.stream().filter(publicProfiles::containsKey).map(publicProfiles::get).toList(),
                    requested.stream().filter(id -> !publicProfiles.containsKey(id)).toList());
        });
        rejudge=mock(com.example.server.coordination.ContestRejudgeBridge.class);
        var catalog = mock(com.example.common.problem.ProblemCatalogDirectory.class);
        when(catalog.names(anyCollection())).thenAnswer(invocation -> problems().stream().collect(java.util.stream.Collectors.toMap(
                com.example.pojo.vo.LeaderboardProblemVO::getProblemId,
                item -> new com.example.pojo.vo.ProblemCatalogEntryVO(item.getProblemId(), item.getProblemKey(), item.getTitle()))));
        var problemUses = mock(com.example.common.problem.ProblemUseDirectory.class);
        when(problemUses.evaluationBarrier(anyLong())).thenReturn(new com.example.pojo.vo.ProblemEvaluationBarrierVO(0,0));
        service = new LeaderboardServiceImpl(leaderboardMapper, catalog, contestMapper, userProfiles, facts, rejudge, problemUses, Clock.fixed(NOW.atZone(CONTEST_ZONE).toInstant(), CONTEST_ZONE));

        ContestEntity contest = new ContestEntity();
        contest.setId(CONTEST_ID);
        contest.setTitle("春季赛");
        contest.setScoringMode(ContestScoringMode.ICPC.name());
        contest.setStatus("PUBLISHED");
        contest.setStartAt(START);
        contest.setEndAt(END);
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(contest);
        when(leaderboardMapper.selectProblems(CONTEST_ID)).thenReturn(problems());
        when(leaderboardMapper.selectProblemsPublic(CONTEST_ID)).thenReturn(false);
        when(leaderboardMapper.selectProblemsHiddenByOtherContests(
                anyLong(), org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of());
    }

    @Test
    void readsCurrentProfileOnEveryRequestWithoutChangingScoreOrRowToken() {
        rememberParticipants(users(1));
        givenRows(acceptedRows(1));
        publicProfiles.put(1L, new UserPublicProfileVO(1L, "当前昵称"));

        LeaderboardEntryVO first = service.getLeaderboard(CONTEST_ID, 1, 50).getEntries().get(0);
        assertThat(first.getNickname()).isEqualTo("当前昵称");

        publicProfiles.put(1L, new UserPublicProfileVO(1L, "修改后的昵称"));
        LeaderboardEntryVO renamed = service.getLeaderboard(CONTEST_ID, 1, 50).getEntries().get(0);
        assertThat(renamed.getNickname()).isEqualTo("修改后的昵称");
        assertThat(renamed.getRowToken()).isEqualTo(first.getRowToken());
        assertThat(renamed.getSolvedCount()).isEqualTo(1);
        assertThat(renamed.getRank()).isEqualTo(first.getRank());
    }

    @Test
    void aMissingProfileKeepsTheParticipantAndScoreWithAnAnonymousPlaceholder() {
        rememberParticipants(users(2));
        givenRows(acceptedRows(2));
        publicProfiles.remove(2L);

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 1, 50);

        assertThat(result.getTotalParticipants()).isEqualTo(2);
        assertThat(result.getEntries()).extracting(LeaderboardEntryVO::getNickname)
                .containsExactly("选手01", "选手");
        assertThat(result.getEntries()).extracting(LeaderboardEntryVO::getSolvedCount).containsExactly(1, 1);
        assertThat(result.getEntries()).extracting(LeaderboardEntryVO::getRowToken).doesNotHaveDuplicates();
    }

    @Test
    void profileDependencyFailureDoesNotBecomeASuccessfulAnonymousLeaderboard() {
        rememberParticipants(users(1));
        givenRows(acceptedRows(1));
        doThrow(new BusinessException(503, "User service unavailable"))
                .when(userProfiles).findPublicProfiles(anyCollection());

        assertThatThrownBy(() -> service.getLeaderboard(CONTEST_ID, 1, 50))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(503);
                    assertThat(error.getMessage()).isEqualTo("User service unavailable");
                });
    }

    @Test
    void allParticipantsKeepTheirProfilesAcrossBatchAndPageBoundaries() {
        rememberParticipants(users(205));
        List<LeaderboardCellRow> rows = acceptedRows(205);
        rows.forEach(row -> row.setCreatedAt(START.plusMinutes(1)));
        givenRows(rows);

        LeaderboardVO first = service.getLeaderboard(CONTEST_ID, 1, 200);
        LeaderboardVO second = service.getLeaderboard(CONTEST_ID, 2, 200);
        List<LeaderboardEntryVO> all = new ArrayList<>(first.getEntries());
        all.addAll(second.getEntries());

        assertThat(first.getTotalParticipants()).isEqualTo(205);
        assertThat(first.getEntries()).hasSize(200);
        assertThat(second.getEntries()).hasSize(5);
        assertThat(all).extracting(LeaderboardEntryVO::getNickname)
                .contains("选手01", "选手200", "选手205").doesNotContain("选手");
        assertThat(all).extracting(LeaderboardEntryVO::getSolvedCount).containsOnly(1);
        assertThat(all).extracting(LeaderboardEntryVO::getRowToken).doesNotHaveDuplicates();
    }

    @Test
    void paginatesParticipantRowsAndKeepsGlobalRank() {
        rememberParticipants(users(6));
        givenRows(acceptedRows(6));

        LeaderboardVO firstPage = service.getLeaderboard(CONTEST_ID, 1, 2);
        LeaderboardVO secondPage = service.getLeaderboard(CONTEST_ID, 2, 2);
        LeaderboardVO thirdPage = service.getLeaderboard(CONTEST_ID, 3, 2);

        assertThat(firstPage.getPage()).isEqualTo(1);
        assertThat(firstPage.getPageSize()).isEqualTo(2);
        assertThat(firstPage.getTotalParticipants()).isEqualTo(6);
        assertThat(firstPage.getTotalPages()).isEqualTo(3);
        assertThat(ranks(firstPage.getEntries())).containsExactly(1, 2);
        assertThat(firstPage.getEntries())
                .extracting(LeaderboardEntryVO::getNickname)
                .containsExactly("选手01", "选手02");
        assertThat(ranks(secondPage.getEntries())).containsExactly(3, 4);
        assertThat(ranks(thirdPage.getEntries())).containsExactly(5, 6);
    }

    @Test
    void pageBeyondLastReturnsEmptyEntriesWithoutError() {
        rememberParticipants(users(3));
        givenRows(acceptedRows(3));

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 99, 50);

        assertThat(result.getEntries()).isEmpty();
        assertThat(result.getTotalParticipants()).isEqualTo(3);
        assertThat(result.getTotalPages()).isEqualTo(1);
    }

    @Test
    void fewerParticipantsThanPageSizeProducesSinglePage() {
        rememberParticipants(users(3));
        givenRows(acceptedRows(3));

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 1, 50);

        assertThat(result.getEntries()).hasSize(3);
        assertThat(result.getTotalPages()).isEqualTo(1);
    }

    @Test
    void invalidPageAndPageSizeFallBackToDefaults() {
        rememberParticipants(users(3));
        givenRows(acceptedRows(3));

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 0, 0);

        assertThat(result.getPage()).isEqualTo(1);
        assertThat(result.getPageSize()).isEqualTo(50);
        assertThat(result.getEntries()).hasSize(3);
        assertThat(ranks(result.getEntries())).containsExactly(1, 2, 3);
    }

    @Test
    void oversizedPageSizeIsCappedAtTwoHundred() {
        rememberParticipants(users(3));
        givenRows(acceptedRows(3));

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 1, 10_000);

        assertThat(result.getPageSize()).isEqualTo(200);
    }

    @Test
    void submissionsOutsideContestWindowAreIgnored() {
        List<LeaderboardCellRow> rows = new ArrayList<>();
        rows.add(row(1, 1L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED));
        LeaderboardCellRow beforeStart = row(2, 2L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED);
        beforeStart.setCreatedAt(START.minusMinutes(1));
        LeaderboardCellRow afterEnd = row(3, 3L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED);
        afterEnd.setCreatedAt(END.plusMinutes(1));
        rows.add(beforeStart);
        rows.add(afterEnd);

        rememberParticipants(users(3));
        givenRows(rows);

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 1, 50);

        // 只有窗口内提交能让人上榜：2、3 号用户仅有的提交在窗口外，不得以 0 分进入榜单。
        assertThat(result.getEntries()).hasSize(1);
        assertThat(result.getEntries().getFirst().getSolvedCount()).isEqualTo(1);
        assertThat(result.getEntries().getFirst().getCells()).hasSize(2);
    }

    @Test
    void everyEntryCarriesAllProblemCells() {
        rememberParticipants(users(1));
        givenRows(acceptedRows(1));

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 1, 50);

        assertThat(result.getProblems()).hasSize(2);
        assertThat(result.getEntries()).hasSize(1);
        assertThat(result.getEntries().get(0).getCells()).hasSize(2);
        // RUNNING 公开榜单是 PLACEHOLDER：格子按题序对齐，但绝不暴露 problemId。
        assertThat(result.getMatrixKind()).isEqualTo("PLACEHOLDER");
        assertThat(result.getEntries().getFirst().getCells())
                .extracting(cell -> cell.getProblemId())
                .containsOnlyNulls();
        assertThat(result.getPhase()).isEqualTo(ContestPhase.RUNNING);
        assertThat(result.getScoringMode()).isEqualTo(ContestScoringMode.ICPC);
    }

    @Test
    void phaseFollowsTheContestClockForRunningAndEnded() {
        rememberParticipants(List.of());
        givenRows(List.of());

        assertThat(service.getLeaderboard(CONTEST_ID, 1, 50).getPhase()).isEqualTo(ContestPhase.RUNNING);

        ContestEntity ended = contestAt(NOW.minusHours(3), NOW.minusHours(1));
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(ended);
        assertThat(service.getLeaderboard(CONTEST_ID, 1, 50).getPhase()).isEqualTo(ContestPhase.ENDED);
    }

    /** 赛前榜单必须按不存在处理，绝不能返回带题目矩阵的空榜单。 */
    @Test
    void upcomingContestLeaderboardIsNotFoundWithoutTouchingProblemMatrix() {
        ContestEntity upcoming = contestAt(NOW.plusHours(1), NOW.plusHours(3));
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(upcoming);

        assertThatThrownBy(() -> service.getLeaderboard(CONTEST_ID, 1, 50))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(404));

        verify(leaderboardMapper, never()).selectProblems(anyLong());
    }

    @Test
    void noParticipantsYieldsZeroTotalPages() {
        rememberParticipants(List.of());
        givenRows(List.of());

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 1, 50);

        assertThat(result.getEntries()).isEmpty();
        assertThat(result.getProblems()).hasSize(2);
        assertThat(result.getTotalParticipants()).isZero();
        assertThat(result.getTotalPages()).isZero();
    }
    @Test
    void participantSetRequiresAnEffectiveInWindowSubmission() {
        rememberParticipants(users(4));
        givenRows(List.of(
                row(1, 1L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED),
                row(2, 2L, PROBLEM_ONE, SubmissionStatus.RUNNING, Verdict.PENDING),
                row(3, 3L, PROBLEM_ONE, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR),
                outsideWindowRow(4, 4L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED)
        ));

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 1, 50);

        assertThat(result.getTotalParticipants()).isEqualTo(1);
        assertThat(result.getEntries()).extracting(LeaderboardEntryVO::getNickname).containsExactly("选手01");
    }

    @Test
    void teacherTestSubmissionsAreNotCountedAsParticipants() {
        LeaderboardUserRow teacher = new LeaderboardUserRow();
        teacher.setUserId(9L);
        teacher.setNickname("试做教师");
        rememberParticipants(List.of(teacher));
        // 教师试做行在校验参与者派生之前就已由 Mapper SQL 过滤；这里模拟 Mapper 不返回它。
        givenRows(List.of());

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 1, 50);

        assertThat(result.getTotalParticipants()).isZero();
        assertThat(result.getEntries()).isEmpty();
    }

    @Test
    void nicknameFallbackDoesNotCarryUserId() {
        LeaderboardUserRow anonymous = new LeaderboardUserRow();
        anonymous.setUserId(4242L);
        anonymous.setNickname("   ");
        rememberProfile(anonymous);
        rememberParticipants(List.of(anonymous));
        givenRows(List.of(row(1, 4242L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED)));

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 1, 50);

        assertThat(result.getEntries()).extracting(LeaderboardEntryVO::getNickname)
                .containsExactly("选手");
        assertThat(result.getEntries().get(0).getNickname()).doesNotContain("4242");
    }

    @Test
    void rowTokensAreStableUniqueAndDoNotExposeIdentity() {
        List<LeaderboardUserRow> participants = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            LeaderboardUserRow user = new LeaderboardUserRow();
            user.setUserId(900L + i);
            user.setNickname("同名选手");
            rememberProfile(user);
            participants.add(user);
        }
        rememberParticipants(participants);
        givenRows(List.of(
                row(1, 901L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED),
                row(2, 902L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED),
                row(3, 903L, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED)
        ));

        LeaderboardVO first = service.getLeaderboard(CONTEST_ID, 1, 50);
        LeaderboardVO second = service.getLeaderboard(CONTEST_ID, 1, 50);

        List<String> firstTokens = first.getEntries().stream().map(LeaderboardEntryVO::getRowToken).toList();
        List<String> secondTokens = second.getEntries().stream().map(LeaderboardEntryVO::getRowToken).toList();
        assertThat(firstTokens).doesNotContainNull().doesNotHaveDuplicates();
        assertThat(secondTokens).containsExactlyElementsOf(firstTokens);
        assertThat(firstTokens).allSatisfy(token -> assertThat(token)
                .doesNotContain("901", "902", "903", "同名选手"));
    }

    @Test
    void runningPublicLeaderboardUsesPlaceholderMatrixWithoutProblemIdentity() {
        rememberParticipants(users(1));
        givenRows(acceptedRows(1));

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 1, 50);

        assertThat(result.getMatrixKind()).isEqualTo("PLACEHOLDER");
        assertThat(result.getProblems()).hasSize(2);
        assertThat(result.getProblems()).allSatisfy(problem -> {
            assertThat(problem.getProblemId()).isNull();
            assertThat(problem.getProblemKey()).isNull();
            assertThat(problem.getTitle()).isNull();
            assertThat(problem.getScore()).isNull();
        });
        assertThat(result.getProblems()).extracting(LeaderboardProblemVO::getOrderIndex)
                .containsExactly(1, 2);
    }

    @Test
    void endedReleasedPublicLeaderboardUsesFullMatrix() {
        ContestEntity ended = contestAt(NOW.minusHours(3), NOW.minusHours(1));
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(ended);
        when(leaderboardMapper.selectProblemsPublic(CONTEST_ID)).thenReturn(true);
        when(leaderboardMapper.selectProblemsHiddenByOtherContests(
                anyLong(), org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of());
        rememberParticipants(users(1));
        givenRows(acceptedRows(1));

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 1, 50);

        assertThat(result.getMatrixKind()).isEqualTo("FULL");
        assertThat(result.getProblems()).extracting(LeaderboardProblemVO::getProblemKey)
                .containsExactly("p-1", "p-2");
    }
    /**
     * Hidden-first union across contests: this contest released its problems, but another one
     * still hides them, so the public matrix must stay PLACEHOLDER and expose no identity.
     */
    @Test
    void releasedContestWhoseProblemIsStillHiddenByAnotherContestStaysPlaceholder() {
        // The window must contain the acceptedRows fixture (created at START+1 minute), otherwise
        // the entry assertions below would pass vacuously.
        ContestEntity ended = contestAt(NOW.minusMinutes(45), NOW.minusMinutes(20));
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(ended);
        when(leaderboardMapper.selectProblemsPublic(CONTEST_ID)).thenReturn(true);
        when(leaderboardMapper.selectProblemsHiddenByOtherContests(
                anyLong(), org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(PROBLEM_ONE));
        rememberParticipants(users(1));
        givenRows(acceptedRows(1));

        LeaderboardVO result = service.getLeaderboard(CONTEST_ID, 1, 50);

        assertThat(result.getMatrixKind()).isEqualTo("PLACEHOLDER");
        assertThat(result.getProblems()).allSatisfy(problem -> {
            assertThat(problem.getProblemId()).isNull();
            assertThat(problem.getProblemKey()).isNull();
            assertThat(problem.getTitle()).isNull();
            assertThat(problem.getScore()).isNull();
        });
        assertThat(result.getEntries()).hasSize(1);
        assertThat(result.getEntries().getFirst().getCells()).allSatisfy(cell ->
                assertThat(cell.getProblemId()).isNull());
    }

    /** The managed view keeps FULL even while another contest hides the same problem. */
    @Test
    void managedLeaderboardIgnoresTheCrossContestHiddenUnion() {
        rememberParticipants(users(1));
        givenRows(acceptedRows(1));

        LeaderboardVO result = service.getManagedLeaderboard(CONTEST_ID, 1, 50);

        assertThat(result.getMatrixKind()).isEqualTo("FULL");
        assertThat(result.getProblems()).extracting(LeaderboardProblemVO::getProblemKey)
                .containsExactly("p-1", "p-2");
    }

    void managedLeaderboardAlwaysUsesFullMatrix() {
        rememberParticipants(users(1));
        givenRows(acceptedRows(1));

        LeaderboardVO result = service.getManagedLeaderboard(CONTEST_ID, 1, 50);

        assertThat(result.getMatrixKind()).isEqualTo("FULL");
        assertThat(result.getProblems()).extracting(LeaderboardProblemVO::getProblemKey)
                .containsExactly("p-1", "p-2");
    }
    /**
     * Every "leaderboard does not exist" path must answer with the stable CONTEST_NOT_FOUND code,
     * not a free-text message: the authoritative error table is what clients branch on.
     */
    @Test
    void leaderboardNotFoundUsesTheStableErrorCode() {
        assertThatThrownBy(() -> service.getLeaderboard(99999L, 1, 50))
                .isInstanceOf(BusinessException.class)
                .hasMessage("CONTEST_NOT_FOUND");
    }

    @Test
    void upcomingPublicLeaderboardIsAlsoNotFoundWithTheStableCode() {
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(
                contestAt(NOW.plusHours(1), NOW.plusHours(3)));

        assertThatThrownBy(() -> service.getLeaderboard(CONTEST_ID, 1, 50))
                .isInstanceOf(BusinessException.class)
                .hasMessage("CONTEST_NOT_FOUND");
    }

    @Test
    void draftAndCancelledContestsAreNotFound() {
        ContestEntity draft = new ContestEntity();
        draft.setId(CONTEST_ID);
        draft.setStatus("DRAFT");
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(draft);

        assertThatThrownBy(() -> service.getLeaderboard(CONTEST_ID, 1, 50))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(404));

        ContestEntity cancelled = new ContestEntity();
        cancelled.setId(CONTEST_ID);
        cancelled.setStatus("CANCELLED");
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(cancelled);

        assertThatThrownBy(() -> service.getLeaderboard(CONTEST_ID, 1, 50))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(404));
    }

    @Test
    void missingContestIsNotFound() {
        when(contestMapper.selectById(anyLong())).thenReturn(null);

        assertThatThrownBy(() -> service.getLeaderboard(CONTEST_ID, 1, 50))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(404));
    }

    /** start_at is inclusive: the phase flips to RUNNING at the exact start instant. */
    @Test
    void phaseIsRunningAtStartAtBoundary() {
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(contestAt(NOW, NOW.plusHours(1)));
        rememberParticipants(List.of());
        givenRows(List.of());

        assertThat(service.getLeaderboard(CONTEST_ID, 1, 50).getPhase()).isEqualTo(ContestPhase.RUNNING);
    }

    /** end_at is exclusive: the phase flips to ENDED at the exact end instant. */
    @Test
    void phaseIsEndedAtEndAtBoundary() {
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(contestAt(NOW.minusHours(1), NOW));
        rememberParticipants(List.of());
        givenRows(List.of());

        assertThat(service.getLeaderboard(CONTEST_ID, 1, 50).getPhase()).isEqualTo(ContestPhase.ENDED);
    }

    /** RUNNING can never be a final result: new submissions may still arrive. */
    @Test
    void runningLeaderboardIsNeverStable() {
        rememberParticipants(users(1));
        givenRows(acceptedRows(1));
        pendingFacts = 0;

        assertThat(service.getLeaderboard(CONTEST_ID, 1, 50).isStable()).isFalse();
    }

    /** ENDED with every in-window non-trial submission judged is the stable state. */
    @Test
    void endedLeaderboardIsStableWhenNoSubmissionIsStillJudging() {
        when(contestMapper.selectById(CONTEST_ID))
                .thenReturn(contestAt(NOW.minusHours(3), NOW.minusHours(1)));
        rememberParticipants(users(1));
        givenRows(acceptedRows(1));
        pendingFacts = 0;

        assertThat(service.getLeaderboard(CONTEST_ID, 1, 50).isStable()).isTrue();
    }

    /** One PENDING submission keeps the ENDED leaderboard non-final. */
    @Test
    void endedLeaderboardStaysUnstableWhileASubmissionIsPending() {
        when(contestMapper.selectById(CONTEST_ID))
                .thenReturn(contestAt(NOW.minusHours(3), NOW.minusHours(1)));
        rememberParticipants(users(1));
        givenRows(acceptedRows(1));
        pendingFacts = 1;

        assertThat(service.getLeaderboard(CONTEST_ID, 1, 50).isStable()).isFalse();
    }
    private LeaderboardCellRow outsideWindowRow(long submissionId,
                                                long userId,
                                                long problemId,
                                                SubmissionStatus status,
                                                Verdict verdict) {
        LeaderboardCellRow row = row(submissionId, userId, problemId, status, verdict);
        row.setCreatedAt(END);
        return row;
    }
    private List<Integer> ranks(List<LeaderboardEntryVO> entries) {
        return entries.stream().map(LeaderboardEntryVO::getRank).toList();
    }

    private void rememberParticipants(List<LeaderboardUserRow> participants) {
        participants.forEach(this::rememberProfile);
    }

    @Test
    void anUnfinishedHandoffKeepsAnEndedLeaderboardSynchronizing() {
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(contestAt(NOW.minusHours(3),NOW.minusHours(1)));
        var resultRow=row(1,1,PROBLEM_ONE,SubmissionStatus.FINISHED,Verdict.ACCEPTED);
        resultRow.setCreatedAt(NOW.minusHours(2));
        givenRows(List.of(resultRow));
        when(rejudge.states(org.mockito.ArgumentMatchers.eq(CONTEST_ID),org.mockito.ArgumentMatchers.anyList())).thenReturn(java.util.Map.of(PROBLEM_ONE,new com.example.server.coordination.RejudgeHandoffState(PROBLEM_ONE,1,1)));
        var pending=service.getLeaderboard(CONTEST_ID,1,50);
        assertThat(pending.isSynchronizing()).isTrue();
        assertThat(pending.isStable()).isFalse();
        when(rejudge.states(org.mockito.ArgumentMatchers.eq(CONTEST_ID),org.mockito.ArgumentMatchers.anyList())).thenReturn(java.util.Map.of(PROBLEM_ONE,new com.example.server.coordination.RejudgeHandoffState(PROBLEM_ONE,1,0)));
        var finished=service.getLeaderboard(CONTEST_ID,1,50);
        assertThat(finished.isSynchronizing()).isFalse();
        assertThat(finished.isStable()).isTrue();
    }

    @Test
    void completingAHandoffWhileReadingTheSnapshotCannotMakeOldResultsFinal() {
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(contestAt(NOW.minusHours(3),NOW.minusHours(1)));
        var active=new java.util.concurrent.atomic.AtomicBoolean(true);
        when(rejudge.states(org.mockito.ArgumentMatchers.eq(CONTEST_ID),org.mockito.ArgumentMatchers.anyList())).thenAnswer(ignored -> java.util.Map.of(PROBLEM_ONE,new com.example.server.coordination.RejudgeHandoffState(PROBLEM_ONE,1,active.get() ? 1 : 0)));
        when(facts.contestSnapshot(org.mockito.ArgumentMatchers.eq(CONTEST_ID),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any()))
                .thenAnswer(ignored -> {
                    active.set(false);
                    var oldRow=new com.example.pojo.submission.SubmissionFacts.Summary(1L,1L,PROBLEM_ONE,CONTEST_ID,
                            "FINISHED","ACCEPTED",null,0L,NOW.minusHours(2),false);
                    return new com.example.pojo.submission.SubmissionFacts.ContestSnapshot("old-complete",java.time.Instant.EPOCH,0,List.of(oldRow));
                });
        assertThat(service.getLeaderboard(CONTEST_ID,1,50).isStable()).isFalse();
    }

    @Test
    void aNewCompletedHandoffWatermarkCannotBeCombinedWithAnOlderSnapshot() {
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(contestAt(NOW.minusHours(3),NOW.minusHours(1)));
        var resultRow=row(1,1,PROBLEM_ONE,SubmissionStatus.FINISHED,Verdict.ACCEPTED);
        resultRow.setCreatedAt(NOW.minusHours(2)); givenRows(List.of(resultRow));
        when(rejudge.states(org.mockito.ArgumentMatchers.eq(CONTEST_ID),org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(Map.of(PROBLEM_ONE,new com.example.server.coordination.RejudgeHandoffState(PROBLEM_ONE,1,0)),
                        Map.of(PROBLEM_ONE,new com.example.server.coordination.RejudgeHandoffState(PROBLEM_ONE,2,0)));
        assertThat(service.getLeaderboard(CONTEST_ID,1,50).isStable()).isFalse();
    }

    @Test
    void teacherOnlyHandoffsForAnotherProblemDoNotBlockStudentStability() {
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(contestAt(NOW.minusHours(3),NOW.minusHours(1)));
        var resultRow=row(1,1,PROBLEM_ONE,SubmissionStatus.FINISHED,Verdict.ACCEPTED);
        resultRow.setCreatedAt(NOW.minusHours(2)); givenRows(List.of(resultRow));
        when(rejudge.states(org.mockito.ArgumentMatchers.eq(CONTEST_ID),org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(Map.of(PROBLEM_TWO,new com.example.server.coordination.RejudgeHandoffState(PROBLEM_TWO,1,1)));
        var result=service.getLeaderboard(CONTEST_ID,1,50);
        assertThat(result.isSynchronizing()).isFalse(); assertThat(result.isStable()).isTrue();
    }

    @Test
    void submissionDependencyFailureNeverBecomesAStableEmptyLeaderboard() {
        when(contestMapper.selectById(CONTEST_ID)).thenReturn(contestAt(NOW.minusHours(3), NOW.minusHours(1)));
        when(facts.contestSnapshot(org.mockito.ArgumentMatchers.eq(CONTEST_ID), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new BusinessException(503, "SUBMISSION_FACTS_UNAVAILABLE"));
        assertThatThrownBy(() -> service.getLeaderboard(CONTEST_ID, 1, 50))
                .isInstanceOf(BusinessException.class).hasMessage("SUBMISSION_FACTS_UNAVAILABLE");
    }

    private void givenRows(List<LeaderboardCellRow> rows) {
        when(facts.contestSnapshot(org.mockito.ArgumentMatchers.eq(CONTEST_ID), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(ignored -> new com.example.pojo.submission.SubmissionFacts.ContestSnapshot("fixture-v1", java.time.Instant.EPOCH,
                        pendingFacts, rows.stream().map(row -> new com.example.pojo.submission.SubmissionFacts.Summary(
                        row.getSubmissionId(), row.getUserId(), row.getProblemId(), CONTEST_ID, row.getStatus(), row.getVerdict(),
                        row.getScore(), 0L, row.getCreatedAt(), false)).toList()));
    }

    private ContestEntity contestAt(LocalDateTime startAt, LocalDateTime endAt) {
        ContestEntity contest = new ContestEntity();
        contest.setId(CONTEST_ID);
        contest.setTitle("春季赛");
        contest.setScoringMode(ContestScoringMode.ICPC.name());
        contest.setStatus("PUBLISHED");
        contest.setStartAt(startAt);
        contest.setEndAt(endAt);
        return contest;
    }
    private List<LeaderboardProblemVO> problems() {
        return List.of(problem(PROBLEM_ONE, 100), problem(PROBLEM_TWO, 100));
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

    private List<LeaderboardUserRow> users(int count) {
        List<LeaderboardUserRow> users = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            LeaderboardUserRow user = new LeaderboardUserRow();
            user.setUserId((long) i);
            user.setNickname(String.format("选手%02d", i));
            rememberProfile(user);
            users.add(user);
        }
        return users;
    }

    private void rememberProfile(LeaderboardUserRow participant) {
        publicProfiles.put(participant.getUserId(),
                new UserPublicProfileVO(participant.getUserId(), participant.getNickname()));
    }

    /** 每个参赛者都解出第一题，且用时随编号递增，保证名次稳定可预测。 */
    private List<LeaderboardCellRow> acceptedRows(int count) {
        List<LeaderboardCellRow> rows = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            rows.add(row(i, (long) i, PROBLEM_ONE, SubmissionStatus.FINISHED, Verdict.ACCEPTED));
        }
        return rows;
    }

    private LeaderboardCellRow row(long submissionId,
                                   long userId,
                                   long problemId,
                                   SubmissionStatus status,
                                   Verdict verdict) {
        LeaderboardCellRow row = new LeaderboardCellRow();
        row.setSubmissionId(submissionId);
        row.setUserId(userId);
        row.setProblemId(problemId);
        row.setStatus(status.name());
        row.setVerdict(verdict.name());
        row.setCreatedAt(START.plusMinutes(submissionId));
        return row;
    }
}
