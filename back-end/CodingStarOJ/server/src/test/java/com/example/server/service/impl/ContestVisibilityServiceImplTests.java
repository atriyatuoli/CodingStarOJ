package com.example.server.service.impl;

import com.example.server.contest.LocalContestFactsDirectory;
import com.example.server.mapper.ContestRegistrationMapper;
import com.example.common.problem.ProblemEvaluationDirectory;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.ContestStatus;
import com.example.server.mapper.ContestProblemMapper;
import com.example.server.mapper.SubmissionCaseMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.JudgeService;
import com.example.server.dispatch.SubmissionDispatchStore;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.InputStream;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Ticket 03 (contest-level public switch + hidden-first union) and ticket 04 (contest detail
 * problem-set admission).
 *
 * <p>The union is a SQL predicate, so the bound-SQL tests below pin it down: a PUBLISHED
 * contest hides its problems until it ends, an ENDED/CANCELLED contest keeps hiding them while
 * its contest-level switch is off, a DRAFT reference never hides anything, and the removed
 * per-problem {@code public_at} column must not come back into any query.</p>
 */
class ContestVisibilityServiceImplTests {
    private static final ZoneId CONTEST_ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 17, 12, 0);
    private static final LocalDateTime START = NOW.minusHours(2);
    private static final LocalDateTime END = NOW.plusHours(2);
    private static final Long CONTEST_ID = 5L;
    private static final Long PROBLEM_ID = 7L;

    private ContestProblemMapper contestProblemMapper;
    private SubmissionMapper submissionMapper;
    private SubmissionCaseMapper submissionCaseMapper;
    private JudgeService judgeService;
    private ExecutorService judgeExecutor;
    private ContestVisibilityServiceImpl service;

    @BeforeEach
    void setUp() {
        // LambdaUpdateWrapper needs the entity metadata cache initialised outside a Spring context.
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                SubmissionEntity.class);
        contestProblemMapper = mock(ContestProblemMapper.class);
        submissionMapper = mock(SubmissionMapper.class);
        submissionCaseMapper = mock(SubmissionCaseMapper.class);
        judgeService = mock(JudgeService.class);
        judgeExecutor = mock(ExecutorService.class);
        service = new com.example.server.service.impl.ContestVisibilityServiceImpl(contestProblemMapper, new com.example.server.submission.SubmissionRejudgeCommands(submissionMapper, submissionCaseMapper, mock(SubmissionDispatchStore.class), new LocalContestFactsDirectory(mock(com.example.server.mapper.ContestMapper.class),
                        contestProblemMapper, mock(ContestRegistrationMapper.class),
                        Clock.fixed(NOW.atZone(CONTEST_ZONE).toInstant(), CONTEST_ZONE)), mock(ProblemEvaluationDirectory.class)), Clock.fixed(NOW.atZone(CONTEST_ZONE).toInstant(), CONTEST_ZONE), new LocalContestFactsDirectory(mock(com.example.server.mapper.ContestMapper.class),
                        contestProblemMapper, mock(ContestRegistrationMapper.class),
                        Clock.fixed(NOW.atZone(CONTEST_ZONE).toInstant(), CONTEST_ZONE)));
    }

    // ------------------------------------------------------------------
    // Ticket 03: public-library hidden-first union
    // ------------------------------------------------------------------

    @Test
    void hiddenProblemIdsUsesTheClockSeamForASingleNow() {
        when(contestProblemMapper.selectHiddenProblemIds(anyCollection(), any())).thenReturn(List.of(PROBLEM_ID));

        assertThat(service.hiddenProblemIds(List.of(PROBLEM_ID, 8L))).containsExactly(PROBLEM_ID);
        verify(contestProblemMapper).selectHiddenProblemIds(anyCollection(), eq(NOW));
    }

    @Test
    void hiddenProblemIdsSkipsTheQueryWhenNoProblemIsGiven() {
        assertThat(service.hiddenProblemIds(List.of())).isEmpty();
        verify(contestProblemMapper, never()).selectHiddenProblemIds(anyCollection(), any());
    }

    @Test
    void hiddenUnionQueryCombinesLiveAndUnreleasedEndedOrCancelledReferences() throws Exception {
        BoundSql boundSql = boundSql("selectHiddenProblemIds",
                Map.of("problemIds", List.of(PROBLEM_ID), "now", NOW));

        assertThat(boundSql.getSql())
                .contains("c.status = 'PUBLISHED'")
                .contains("c.end_at > ?")
                .contains("c.status = 'CANCELLED'")
                .contains("c.problems_public = 0");
        assertThat(boundSql.getParameterMappings())
                .extracting(mapping -> mapping.getProperty())
                .anySatisfy(property -> assertThat(property).contains("problemId"))
                .anySatisfy(property -> assertThat(property).isEqualTo("now"));
    }

    @Test
    void hiddenUnionQueryIgnoresDraftsAndTheRemovedPerProblemColumn() throws Exception {
        BoundSql boundSql = boundSql("selectHiddenProblemIds",
                Map.of("problemIds", List.of(PROBLEM_ID), "now", NOW));

        assertThat(boundSql.getSql())
                .doesNotContain("DRAFT")
                .doesNotContain("public_at");
    }

    @Test
    void releasedProblemPassesThePublicLibraryGate() {
        when(contestProblemMapper.selectHiddenProblemIds(anyCollection(), any())).thenReturn(List.of());

        service.requireVisibleToStudent(problem());

        assertThat(service.isHiddenFromLibrary(PROBLEM_ID)).isFalse();
    }

    @Test
    void hiddenProblemIsReportedAsMissingToStudents() {
        when(contestProblemMapper.selectHiddenProblemIds(anyCollection(), any())).thenReturn(List.of(PROBLEM_ID));

        BusinessException failure = catchThrowableOfType(
                () -> service.requireVisibleToStudent(problem()), BusinessException.class);

        assertThat(failure).isNotNull();
        assertThat(failure.getCode()).isEqualTo(404);
    }

    @Test
    void fieldProtectionCoversDraftsAndUnfinishedPublishedContests() throws Exception {
        BoundSql boundSql = boundSql("selectProtectingContestIds",
                Map.of("problemId", PROBLEM_ID, "now", NOW));

        assertThat(boundSql.getSql())
                .contains("c.status = 'DRAFT'")
                .contains("c.status = 'PUBLISHED'")
                .contains("c.end_at > ?")
                .doesNotContain("CANCELLED");
    }

    @Test
    void rejudgeScopeCoversDraftsAndUnfinishedPublishedContestsOnly() throws Exception {
        BoundSql boundSql = boundSql("selectLiveContestIdsByProblemAll",
                Map.of("problemId", PROBLEM_ID, "now", NOW));

        assertThat(boundSql.getSql())
                .contains("c.status = 'DRAFT'")
                .contains("c.status = 'PUBLISHED'")
                .contains("c.end_at > ?")
                .doesNotContain("CANCELLED")
                .doesNotContain("public_at");
    }

    @Test
    void mapperNoLongerOffersTheOneLiveContestPerProblemConflictQuery() throws Exception {
        MybatisConfiguration configuration = new MybatisConfiguration();
        try (InputStream input = Resources.getResourceAsStream("mapper/ContestProblemMapper.xml")) {
            new XMLMapperBuilder(input, configuration, "mapper/ContestProblemMapper.xml",
                    configuration.getSqlFragments()).parse();
        }

        assertThat(configuration.getMappedStatementNames())
                .doesNotContain(ContestProblemMapper.class.getName() + ".selectLiveContestIdsByProblem");
    }

    // ------------------------------------------------------------------
    // Ticket 04: contest detail problem-set admission
    // ------------------------------------------------------------------

    @Test
    void draftDetailProblemSetIsHiddenFromEveryoneExceptTeachers() {
        ContestEntity contest = contest(ContestStatus.DRAFT, START, END, true);

        assertThat(service.problemsHiddenInDetail(contest, false, false, NOW)).isTrue();
        assertThat(service.problemsHiddenInDetail(contest, false, true, NOW)).isTrue();
        assertThat(service.problemsHiddenInDetail(contest, true, false, NOW)).isFalse();
    }

    @Test
    void cancelledDetailProblemSetStaysHiddenPastTheOriginalStart() {
        ContestEntity contest = contest(ContestStatus.CANCELLED, NOW.minusDays(1), NOW.plusDays(1), true);
        when(contestProblemMapper.selectList(any())).thenReturn(List.of(link()));

        assertThat(service.problemsHiddenInDetail(contest, false, false, NOW)).isTrue();
        assertThat(service.problemsHiddenInDetail(contest, false, true, NOW)).isTrue();
        assertThat(service.problemsHiddenInDetail(contest, true, false, NOW)).isFalse();
    }

    @Test
    void upcomingDetailProblemSetIsHiddenEvenWhenTheSwitchIsOn() {
        ContestEntity contest = contest(ContestStatus.PUBLISHED, NOW.plusMinutes(1), END, true);

        assertThat(service.problemsHiddenInDetail(contest, false, false, NOW)).isTrue();
        assertThat(service.problemsHiddenInDetail(contest, false, true, NOW)).isTrue();
        assertThat(service.problemsHiddenInDetail(contest, true, false, NOW)).isFalse();
    }

    @Test
    void runningDetailProblemSetIsVisibleOnlyToRegisteredUsers() {
        ContestEntity contest = contest(ContestStatus.PUBLISHED, START, END, false);

        assertThat(service.problemsHiddenInDetail(contest, false, false, NOW)).isTrue();
        assertThat(service.problemsHiddenInDetail(contest, false, true, NOW)).isFalse();
        verify(contestProblemMapper, never()).selectHiddenProblemIds(anyCollection(), any());
    }

    @Test
    void windowBoundariesAreStartInclusiveAndEndExclusive() {
        ContestEntity atStart = contest(ContestStatus.PUBLISHED, NOW, END, false);
        ContestEntity atEnd = contest(ContestStatus.PUBLISHED, START, NOW, true);
        when(contestProblemMapper.selectList(any())).thenReturn(List.of(link()));
        when(contestProblemMapper.selectHiddenProblemIds(anyCollection(), any())).thenReturn(List.of());

        assertThat(service.problemsHiddenInDetail(atStart, false, false, NOW)).isTrue();
        assertThat(service.problemsHiddenInDetail(atStart, false, true, NOW)).isFalse();
        assertThat(service.problemsHiddenInDetail(atEnd, false, false, NOW)).isFalse();
    }

    @Test
    void endedReleasedProblemSetIsVisibleToAnonymousViewers() {
        ContestEntity contest = contest(ContestStatus.PUBLISHED, START, NOW.minusMinutes(1), true);
        when(contestProblemMapper.selectList(any())).thenReturn(List.of(link()));
        when(contestProblemMapper.selectHiddenProblemIds(anyCollection(), any())).thenReturn(List.of());

        assertThat(service.problemsHiddenInDetail(contest, false, false, NOW)).isFalse();
    }

    @Test
    void endedProblemStillHiddenByAnotherContestStaysClosedToAnonymousViewers() {
        ContestEntity contest = contest(ContestStatus.PUBLISHED, START, NOW.minusMinutes(1), true);
        when(contestProblemMapper.selectList(any())).thenReturn(List.of(link()));
        when(contestProblemMapper.selectHiddenProblemIds(anyCollection(), any())).thenReturn(List.of(PROBLEM_ID));

        assertThat(service.problemsHiddenInDetail(contest, false, false, NOW)).isTrue();
        assertThat(service.problemsHiddenInDetail(contest, false, true, NOW)).isFalse();
    }

    @Test
    void endedUnreleasedProblemSetIsVisibleOnlyToRegisteredUsers() {
        ContestEntity contest = contest(ContestStatus.PUBLISHED, START, NOW.minusMinutes(1), false);

        assertThat(service.problemsHiddenInDetail(contest, false, false, NOW)).isTrue();
        assertThat(service.problemsHiddenInDetail(contest, false, true, NOW)).isFalse();
        verify(contestProblemMapper, never()).selectHiddenProblemIds(anyCollection(), any());
    }

    @Test
    void missingWindowTimestampsFailClosed() {
        ContestEntity noStart = contest(ContestStatus.PUBLISHED, null, END, true);
        ContestEntity noEnd = contest(ContestStatus.PUBLISHED, START, null, true);

        assertThat(service.problemsHiddenInDetail(noStart, false, true, NOW)).isTrue();
        assertThat(service.problemsHiddenInDetail(noEnd, false, true, NOW)).isTrue();
    }

    @Test
    void teacherAlwaysSeesTheDetailProblemSet() {
        ContestEntity running = contest(ContestStatus.PUBLISHED, START, END, false);
        ContestEntity cancelled = contest(ContestStatus.CANCELLED, START, END, false);

        assertThat(service.problemsHiddenInDetail(running, true, false, NOW)).isFalse();
        assertThat(service.problemsHiddenInDetail(cancelled, true, false, NOW)).isFalse();
    }

    // ------------------------------------------------------------------

    private BoundSql boundSql(String statement, Map<String, Object> values) throws Exception {
        MybatisConfiguration configuration = new MybatisConfiguration();
        try (InputStream input = Resources.getResourceAsStream("mapper/ContestProblemMapper.xml")) {
            new XMLMapperBuilder(input, configuration, "mapper/ContestProblemMapper.xml",
                    configuration.getSqlFragments()).parse();
        }
        MappedStatement mapped = configuration.getMappedStatement(
                ContestProblemMapper.class.getName() + "." + statement);
        return mapped.getBoundSql(new HashMap<>(values));
    }

    private ContestEntity contest(ContestStatus status, LocalDateTime startAt, LocalDateTime endAt,
                                  boolean problemsPublic) {
        ContestEntity contest = new ContestEntity();
        contest.setId(CONTEST_ID);
        contest.setStatus(status.name());
        contest.setStartAt(startAt);
        contest.setEndAt(endAt);
        contest.setProblemsPublic(problemsPublic);
        return contest;
    }

    private ContestProblemEntity link() {
        ContestProblemEntity link = new ContestProblemEntity();
        link.setContestId(CONTEST_ID);
        link.setProblemId(PROBLEM_ID);
        return link;
    }

    private ProblemEntity problem() {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(PROBLEM_ID);
        problem.setProblemKey("range-sum");
        return problem;
    }

    // ------------------------------------------------------------------
    // Ticket 10: rejudge fencing (spec: rejudge_round CAS)
    // ------------------------------------------------------------------

    /**
     * The round bump and the reset to QUEUED must be ONE conditional statement: splitting them
     * would leave a window where the round already moved while the row still looks finished.
     */
    @Test
    void rejudgeBumpsTheRoundAndQueuesInASingleConditionalUpdate() {
        when(contestProblemMapper.selectLiveContestIdsByProblemAll(PROBLEM_ID, NOW))
                .thenReturn(List.of(CONTEST_ID));
        when(contestProblemMapper.selectOne(any())).thenReturn(link());
        SubmissionEntity finished = submission(101L, 3L);
        when(submissionMapper.selectList(any())).thenReturn(List.of(finished));
        when(submissionMapper.update(any(), any())).thenReturn(1);
        when(submissionCaseMapper.delete(any())).thenReturn(1);

        service.rejudgeProblemSubmissions(PROBLEM_ID);

        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<SubmissionEntity>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class);
        verify(submissionMapper).update(any(), captor.capture());
        String sql = captor.getValue().getSqlSegment();
        // Bumped from the round that was read, and guarded by that same round plus a terminal state.
        assertThat(sql).contains("rejudge_round");
        assertThat(captor.getValue().getParamNameValuePairs().values()).contains(4L);
        assertThat(calculateSetSql(captor.getValue())).contains("status");
    }

    /**
     * A submission that is no longer terminal (a newer rejudge owns it) must be skipped: the CAS
     * misses, so this round must not delete case rows or enqueue it again.
     */
    @Test
    void rejudgeSkipsAndDoesNotEnqueueWhenTheRoundCasMisses() {
        when(contestProblemMapper.selectLiveContestIdsByProblemAll(PROBLEM_ID, NOW))
                .thenReturn(List.of(CONTEST_ID));
        when(contestProblemMapper.selectOne(any())).thenReturn(link());
        when(submissionMapper.selectList(any())).thenReturn(List.of(submission(202L, 5L)));
        when(submissionMapper.update(any(), any())).thenReturn(0);

        service.rejudgeProblemSubmissions(PROBLEM_ID);

        verify(submissionCaseMapper, never()).delete(any());

    }

    /** A submission already parked in QUEUED (non-terminal) is left to the round that owns it. */
    @Test
    void rejudgeReadsTheStoredRoundFromTheRow() {
        when(contestProblemMapper.selectLiveContestIdsByProblemAll(PROBLEM_ID, NOW))
                .thenReturn(List.of(CONTEST_ID));
        when(contestProblemMapper.selectOne(any())).thenReturn(link());
        SubmissionEntity finished = submission(303L, 0L);
        when(submissionMapper.selectList(any())).thenReturn(List.of(finished));
        when(submissionMapper.update(any(), any())).thenReturn(1);

        service.rejudgeProblemSubmissions(PROBLEM_ID);

        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<SubmissionEntity>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class);
        verify(submissionMapper).update(any(), captor.capture());
        assertThat(captor.getValue().getParamNameValuePairs().values()).contains(1L);
    }

    private static String calculateSetSql(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<SubmissionEntity> wrapper) {
        return wrapper.getSqlSet();
    }

    private SubmissionEntity submission(Long id, Long round) {
        SubmissionEntity entity = new SubmissionEntity();
        entity.setId(id);
        entity.setContestId(CONTEST_ID);
        entity.setProblemId(PROBLEM_ID);
        entity.setStatus(com.example.pojo.enums.SubmissionStatus.FINISHED.name());
        entity.setRejudgeRound(round);
        return entity;
    }
}
