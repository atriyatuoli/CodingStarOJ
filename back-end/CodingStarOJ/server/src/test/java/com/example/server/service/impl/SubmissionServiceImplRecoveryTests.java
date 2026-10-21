package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.properties.JudgeProperties;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.server.mapper.ContestMapper;
import com.example.server.mapper.ContestProblemMapper;
import com.example.server.mapper.SubmissionCaseMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.ContestRegistrationService;
import com.example.server.service.ContestVisibilityService;
import com.example.server.service.JudgeService;
import com.example.server.service.ProblemService;
import com.example.server.service.UserService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Guards the startup reconciliation of interrupted submissions. A restart must fail every row it
 * can no longer finish, including QUEUED rows whose hand-off was lost, while leaving rows that are
 * still inside the configured wait window to the judge. The assertions read the wrappers bound
 * values (status/verdict/cutoff/finishedAt) rather than the generated SQL text, so they keep
 * describing behavior when MyBatis builds the statement differently.
 */
class SubmissionServiceImplRecoveryTests {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 17, 12, 0);
    private static final long DEFAULT_QUEUED_TIMEOUT_MS = 300_000L;
    private static final long ONE_MINUTE_MS = 60_000L;

    private SubmissionMapper submissionMapper;
    private ExecutorService judgeExecutor;
    private JudgeProperties judgeProperties;
    private SubmissionServiceImpl service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                SubmissionEntity.class
        );
        submissionMapper = mock(SubmissionMapper.class);
        judgeExecutor = mock(ExecutorService.class);
        judgeProperties = new JudgeProperties();
        service = serviceWith(submissionMapper, judgeExecutor, judgeProperties);
    }

    /** A row left COMPILING/RUNNING by the restart is failed at the injected clock time. */
    @Test
    void startupRecoveryFailsCompilingAndRunningRowsAtTheInjectedClockTime() {
        service.recoverInterruptedSubmissions();

        assertThat(sweepContaining(submissionMapper, SubmissionStatus.RUNNING.name())
                .getParamNameValuePairs().values())
                .contains(
                        SubmissionStatus.COMPILING.name(),
                        SubmissionStatus.RUNNING.name(),
                        SubmissionStatus.FAILED.name(),
                        Verdict.SYSTEM_ERROR.name(),
                        NOW);
    }

    /** A QUEUED row created before now - queuedTimeoutMs lost its hand-off and fails closed. */
    @Test
    void startupRecoveryFailsQueuedRowsOlderThanTheConfiguredWaitLimit() {
        service.recoverInterruptedSubmissions();

        assertThat(sweepContaining(submissionMapper, SubmissionStatus.QUEUED.name())
                .getParamNameValuePairs().values())
                .contains(
                        SubmissionStatus.QUEUED.name(),
                        cutoffFor(DEFAULT_QUEUED_TIMEOUT_MS),
                        SubmissionStatus.FAILED.name(),
                        Verdict.SYSTEM_ERROR.name(),
                        NOW);
    }

    /** A QUEUED row still inside the wait window is handed to the judge, never failed. */
    @Test
    void startupRecoveryOnlyReEnqueuesQueuedRowsStillInsideTheWaitLimit() {
        SubmissionEntity waiting = queued(41L, NOW.minusSeconds(30));
        // The database matches no stale row, exactly as it would for a row created after the cutoff.
        when(submissionMapper.update(any(), any())).thenReturn(0);
        when(submissionMapper.selectList(any())).thenReturn(List.of(waiting));

        service.recoverInterruptedSubmissions();

        verify(judgeExecutor, times(1)).execute(any(Runnable.class));
        assertThat(waiting.getCreatedAt()).isAfter(cutoffFor(DEFAULT_QUEUED_TIMEOUT_MS));
        // The only writes are the two bulk sweeps, and none of them targets the waiting row: a
        // per-row failure write would bind its id (or use updateById) and would be caught here.
        assertThat(capturedSweeps(submissionMapper))
                .allSatisfy(wrapper -> assertThat(wrapper.getParamNameValuePairs().values())
                        .doesNotContain(waiting.getId()));
        verify(submissionMapper, never()).updateById(any(SubmissionEntity.class));
        assertThat(sweepContaining(submissionMapper, SubmissionStatus.QUEUED.name())
                .getParamNameValuePairs().values())
                .contains(cutoffFor(DEFAULT_QUEUED_TIMEOUT_MS));
    }

    /** The cutoff follows judge.queued-timeout-ms instead of a hard-coded constant. */
    @Test
    void queuedTimeoutCutoffComesFromJudgePropertiesInsteadOfAHardCodedLimit() {
        service.recoverInterruptedSubmissions();

        SubmissionMapper oneMinuteMapper = mock(SubmissionMapper.class);
        JudgeProperties oneMinuteProperties = new JudgeProperties();
        oneMinuteProperties.setQueuedTimeoutMs(ONE_MINUTE_MS);
        SubmissionServiceImpl oneMinuteService =
                serviceWith(oneMinuteMapper, mock(ExecutorService.class), oneMinuteProperties);
        oneMinuteService.recoverInterruptedSubmissions();

        assertThat(sweepContaining(submissionMapper, SubmissionStatus.QUEUED.name())
                .getParamNameValuePairs().values())
                .contains(cutoffFor(DEFAULT_QUEUED_TIMEOUT_MS))
                .doesNotContain(cutoffFor(ONE_MINUTE_MS));
        assertThat(sweepContaining(oneMinuteMapper, SubmissionStatus.QUEUED.name())
                .getParamNameValuePairs().values())
                .contains(cutoffFor(ONE_MINUTE_MS))
                .doesNotContain(cutoffFor(DEFAULT_QUEUED_TIMEOUT_MS));
    }

    private SubmissionServiceImpl serviceWith(SubmissionMapper mapper, ExecutorService executor,
                                              JudgeProperties properties) {
        return new SubmissionServiceImpl(
                mapper,
                mock(SubmissionCaseMapper.class),
                mock(ProblemService.class),
                mock(UserService.class),
                mock(JudgeService.class),
                executor,
                properties,
                mock(ContestMapper.class),
                mock(ContestProblemMapper.class),
                mock(ContestRegistrationService.class),
                mock(ContestVisibilityService.class),
                Clock.fixed(NOW.atZone(ZONE).toInstant(), ZONE),
                mock(ProblemEvaluationDirectory.class)
        );
    }

    private SubmissionEntity queued(long id, LocalDateTime createdAt) {
        SubmissionEntity entity = new SubmissionEntity();
        entity.setId(id);
        entity.setStatus(SubmissionStatus.QUEUED.name());
        entity.setVerdict(Verdict.PENDING.name());
        entity.setCreatedAt(createdAt);
        return entity;
    }

    private static LocalDateTime cutoffFor(long queuedTimeoutMs) {
        return NOW.minusNanos(queuedTimeoutMs * 1_000_000L);
    }

    @SuppressWarnings("unchecked")
    private static List<LambdaUpdateWrapper<SubmissionEntity>> capturedSweeps(SubmissionMapper mapper) {
        ArgumentCaptor<LambdaUpdateWrapper<SubmissionEntity>> captor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper, atLeastOnce()).update(any(), captor.capture());
        return List.copyOf(captor.getAllValues());
    }

    /** MyBatis-Plus fills the wrapper param map when the SQL segments are first rendered. */
    private static void materializeWrapperSql(LambdaUpdateWrapper<SubmissionEntity> wrapper) {
        wrapper.getSqlSet();
        wrapper.getSqlSegment();
    }

    private static LambdaUpdateWrapper<SubmissionEntity> sweepContaining(SubmissionMapper mapper, String value) {
        return capturedSweeps(mapper).stream()
                .peek(SubmissionServiceImplRecoveryTests::materializeWrapperSql)
                .filter(wrapper -> wrapper.getParamNameValuePairs().containsValue(value))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No recovery sweep bound the value " + value));
    }
}
