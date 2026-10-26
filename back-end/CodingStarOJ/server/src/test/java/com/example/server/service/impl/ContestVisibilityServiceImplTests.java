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
import com.example.submission.mapper.SubmissionCaseMapper;
import com.example.submission.mapper.SubmissionMapper;
import com.example.submission.service.JudgeService;
import com.example.submission.dispatch.SubmissionDispatchStore;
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
    private com.example.server.contest.ContestDetailPolicy detailPolicy;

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
        var clock = Clock.fixed(NOW.atZone(CONTEST_ZONE).toInstant(), CONTEST_ZONE);
        var facts = new LocalContestFactsDirectory(mock(com.example.server.mapper.ContestMapper.class),
                contestProblemMapper, mock(ContestRegistrationMapper.class), clock);
        var evaluations = mock(com.example.server.problem.LocalProblemEvaluationDirectory.class);
        when(evaluations.getFactsById(PROBLEM_ID)).thenReturn(new com.example.pojo.vo.ProblemFactsVO(PROBLEM_ID,
                "range-sum", false, "PUBLISHED", List.of(com.example.pojo.enums.Language.CPP17), true));
        var data = new com.example.pojo.vo.ProblemEvaluationDataVO(1, evaluations.getFactsById(PROBLEM_ID),
                1000, 128, com.example.pojo.vo.ProblemEvaluationDataVO.COMPARISON_POLICY, List.of(), List.of());
        when(evaluations.capture("range-sum")).thenReturn(new com.example.pojo.vo.ProblemEvaluationVO("a".repeat(64), NOW, data));
        service = new ContestVisibilityServiceImpl(facts, evaluations, mock(com.example.common.contest.ContestRejudgeDirectory.class), mock(com.example.server.problem.use.LocalProblemUseDirectory.class));
        detailPolicy = new com.example.server.contest.ContestDetailPolicy(contestProblemMapper, facts, clock);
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

        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, false, NOW)).isTrue();
        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, true, NOW)).isTrue();
        assertThat(detailPolicy.problemsHiddenInDetail(contest, true, false, NOW)).isFalse();
    }

    @Test
    void cancelledDetailProblemSetStaysHiddenPastTheOriginalStart() {
        ContestEntity contest = contest(ContestStatus.CANCELLED, NOW.minusDays(1), NOW.plusDays(1), true);
        when(contestProblemMapper.selectList(any())).thenReturn(List.of(link()));

        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, false, NOW)).isTrue();
        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, true, NOW)).isTrue();
        assertThat(detailPolicy.problemsHiddenInDetail(contest, true, false, NOW)).isFalse();
    }

    @Test
    void upcomingDetailProblemSetIsHiddenEvenWhenTheSwitchIsOn() {
        ContestEntity contest = contest(ContestStatus.PUBLISHED, NOW.plusMinutes(1), END, true);

        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, false, NOW)).isTrue();
        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, true, NOW)).isTrue();
        assertThat(detailPolicy.problemsHiddenInDetail(contest, true, false, NOW)).isFalse();
    }

    @Test
    void runningDetailProblemSetIsVisibleOnlyToRegisteredUsers() {
        ContestEntity contest = contest(ContestStatus.PUBLISHED, START, END, false);

        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, false, NOW)).isTrue();
        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, true, NOW)).isFalse();
        verify(contestProblemMapper, never()).selectHiddenProblemIds(anyCollection(), any());
    }

    @Test
    void windowBoundariesAreStartInclusiveAndEndExclusive() {
        ContestEntity atStart = contest(ContestStatus.PUBLISHED, NOW, END, false);
        ContestEntity atEnd = contest(ContestStatus.PUBLISHED, START, NOW, true);
        when(contestProblemMapper.selectList(any())).thenReturn(List.of(link()));
        when(contestProblemMapper.selectHiddenProblemIds(anyCollection(), any())).thenReturn(List.of());

        assertThat(detailPolicy.problemsHiddenInDetail(atStart, false, false, NOW)).isTrue();
        assertThat(detailPolicy.problemsHiddenInDetail(atStart, false, true, NOW)).isFalse();
        assertThat(detailPolicy.problemsHiddenInDetail(atEnd, false, false, NOW)).isFalse();
    }

    @Test
    void endedReleasedProblemSetIsVisibleToAnonymousViewers() {
        ContestEntity contest = contest(ContestStatus.PUBLISHED, START, NOW.minusMinutes(1), true);
        when(contestProblemMapper.selectList(any())).thenReturn(List.of(link()));
        when(contestProblemMapper.selectHiddenProblemIds(anyCollection(), any())).thenReturn(List.of());

        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, false, NOW)).isFalse();
    }

    @Test
    void endedProblemStillHiddenByAnotherContestStaysClosedToAnonymousViewers() {
        ContestEntity contest = contest(ContestStatus.PUBLISHED, START, NOW.minusMinutes(1), true);
        when(contestProblemMapper.selectList(any())).thenReturn(List.of(link()));
        when(contestProblemMapper.selectHiddenProblemIds(anyCollection(), any())).thenReturn(List.of(PROBLEM_ID));

        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, false, NOW)).isTrue();
        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, true, NOW)).isFalse();
    }

    @Test
    void endedUnreleasedProblemSetIsVisibleOnlyToRegisteredUsers() {
        ContestEntity contest = contest(ContestStatus.PUBLISHED, START, NOW.minusMinutes(1), false);

        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, false, NOW)).isTrue();
        assertThat(detailPolicy.problemsHiddenInDetail(contest, false, true, NOW)).isFalse();
        verify(contestProblemMapper, never()).selectHiddenProblemIds(anyCollection(), any());
    }

    @Test
    void missingWindowTimestampsFailClosed() {
        ContestEntity noStart = contest(ContestStatus.PUBLISHED, null, END, true);
        ContestEntity noEnd = contest(ContestStatus.PUBLISHED, START, null, true);

        assertThat(detailPolicy.problemsHiddenInDetail(noStart, false, true, NOW)).isTrue();
        assertThat(detailPolicy.problemsHiddenInDetail(noEnd, false, true, NOW)).isTrue();
    }

    @Test
    void teacherAlwaysSeesTheDetailProblemSet() {
        ContestEntity running = contest(ContestStatus.PUBLISHED, START, END, false);
        ContestEntity cancelled = contest(ContestStatus.CANCELLED, START, END, false);

        assertThat(detailPolicy.problemsHiddenInDetail(running, true, false, NOW)).isFalse();
        assertThat(detailPolicy.problemsHiddenInDetail(cancelled, true, false, NOW)).isFalse();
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
    @Test
    void affectedContestsUseTheDurableHandoffBoundary() {
        when(contestProblemMapper.selectLiveContestIdsByProblemAll(PROBLEM_ID, NOW)).thenReturn(List.of(CONTEST_ID));
        service.rejudgeProblemSubmissions(PROBLEM_ID);
        // The command no longer reads or writes submission tables in the contest owner.
        verify(submissionMapper,never()).selectList(any());
        verify(submissionMapper,never()).update(any(),any());
    }
}
