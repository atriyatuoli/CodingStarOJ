package com.example.submission.dispatch;

import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.pojo.dto.CreateSubmissionDTO;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.Language;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;

import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Opt-in on an explicitly disposable, pre-migrated MySQL database, never the business DB. */
@EnabledIfEnvironmentVariable(named = "CODINGSTAR_LIVE_MYSQL_DISPATCH", matches = "true")
class MySqlDispatchCapacityLiveTests {
    @Test
    void rejudgeUsingAnOlderRepeatableReadSnapshotCannotOverbookNewlyAcceptedSubmissions() throws Exception {
        String url = System.getenv("CODINGSTAR_DISPATCH_TEST_URL");
        assertThat(url).matches("jdbc:mysql://[^/]+/codingstar_t09capacity_[a-f0-9]{12}\\?.*");
        var source = new DriverManagerDataSource(url, System.getenv("CODINGSTAR_DISPATCH_TEST_USERNAME"),
                System.getenv("CODINGSTAR_DISPATCH_TEST_PASSWORD"));
        try (var database = new DispatchTestStore(source, false); var pool = Executors.newSingleThreadExecutor()) {
            var properties = new JudgeDispatchProperties();
            properties.setMaxPending(1);
            var store = database.store(new JudgeProperties(), properties);
            SubmissionEntity old = submission("old");
            old.setStatus("FINISHED");
            old.setVerdict("ACCEPTED");
            database.submissions.insert(old);
            var snapshotCreated = new CountDownLatch(1);
            var newAccepted = new CountDownLatch(1);
            var outer = database.transactions();
            outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            var rejudge = pool.submit(() -> outer.executeWithoutResult(transaction -> {
                // Establish the same old consistent snapshot as the caller's contest/problem lookup.
                database.submissions.selectById(old.getId());
                snapshotCreated.countDown();
                try {
                    if (!newAccepted.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Acceptance signal timed out");
                } catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
                database.jdbc.update("UPDATE oj_submission SET status='WAITING_DISPATCH',rejudge_round=1 WHERE id=?", old.getId());
                store.enqueueRejudge(old.getId(), 1L);
            }));
            assertThat(snapshotCreated.await(10, TimeUnit.SECONDS)).isTrue();
            var request = new CreateSubmissionDTO();
            request.setIdempotencyKey("new"); request.setProblemId("a-plus-b");
            request.setLanguage(Language.CPP17); request.setSourceCode("code");
            store.accept(submission("new"), request);
            newAccepted.countDown();
            assertThatThrownBy(() -> rejudge.get(15, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(BusinessException.class)
                    .hasStackTraceContaining("SUBMISSION_CAPACITY_EXCEEDED");
            assertThat(database.submissions.selectById(old.getId()).getStatus()).isEqualTo("FINISHED");
            assertThat(database.jdbc.queryForObject("SELECT COUNT(*) FROM oj_judge_task", Integer.class)).isEqualTo(1);
        }
    }

    private SubmissionEntity submission(String key) {
        var row = new SubmissionEntity();
        row.setUserId(10L); row.setProblemId(7L); row.setProblemKey("a-plus-b"); row.setLanguage("CPP17");
        row.setSourceCode("code"); row.setStatus("WAITING_DISPATCH"); row.setVerdict("PENDING");
        row.setIdempotencyKey(key); row.setRejudgeRound(0L); row.setCreatedAt(LocalDateTime.now());
        row.setEvaluationVersion("f".repeat(64)); row.setEvaluationScoringPolicy("LIBRARY_FAIL_FAST_V1");
        row.setTestSubmission(false);
        return row;
    }
}
