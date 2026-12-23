package com.example.contest.domain;

import com.example.common.web.auth.AuthContext;
import com.example.contest.mapper.ContestOperationMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import com.example.common.web.auth.CurrentUser;
import com.example.pojo.enums.UserRole;
import org.h2.api.Trigger;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Database fault seams coordinate genuine competing HTTP requests without mocking the journal. */
public class ContestOperationConcurrencyHttpTests extends ContestHttpFixture {
    @Autowired ContestOperationMapper operations;

    @Test
    @Transactional
    void repeatedOwnershipChecksMustObserveRevokedLeaseInTheSameTransaction() {
        var now = java.time.LocalDateTime.now(clock);
        operations.insert("lease-1", 9L, "UPDATE", "hash", "{}", "{}", "PREPARING", now);
        assertThat(operations.due(now)).containsExactly("lease-1");
        assertThat(operations.claim("lease-1", "owner-a", now, now.plusSeconds(60))).isEqualTo(1);
        var operation = operations.operation("lease-1");
        assertThat(operations.lockOwned(operation, now)).isEqualTo("lease-1");

        // Exercise the lock read even when a write bypasses the MyBatis session cache.
        db.update("UPDATE oj_contest_operation SET fencing_token = fencing_token + 1 WHERE id = ?", "lease-1");
        assertThat(operations.lockOwned(operation, now)).isNull();
        assertThat(operations.transition(operation, "APPLYING", null, now)).isZero();
        assertThat(operations.receipt("lease-1").state()).isEqualTo("PREPARING");
    }

    @Test
    void aLeaseExpiringDuringResolutionRollsBackProgressAndRemainsRecoverable() throws Exception {
        String response = client.perform(put("/api/admin/contests/9").contentType("application/json").content("""
                {"title":"Revised","description":"Statement","scoringMode":"ICPC",
                 "startAt":"2026-10-27T12:00:00","endAt":"2026-10-27T14:00:00",
                 "registrationStartAt":"2026-10-26T10:00:00","registrationEndAt":"2026-10-27T13:00:00",
                 "problems":[{"problemKey":"other","score":1}]}
                """)).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String operationId = json.readTree(response).path("data").path("operation").path("operationId").asText();
        PauseReference.entered = new CountDownLatch(1);
        PauseReference.release = new CountDownLatch(1);
        db.execute("CREATE TRIGGER pause_reference AFTER INSERT ON oj_contest_operation_problem FOR EACH ROW CALL '"
                + PauseReference.class.getName() + "'");
        owner.available = true;
        var pending = authenticated(() -> client.perform(post("/api/admin/contests/9/operations/" + operationId + "/resume"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("RESOLVING")));
        try {
            assertThat(PauseReference.entered.await(10, TimeUnit.SECONDS)).isTrue();
            clock.instant = Instant.parse("2026-10-26T04:02:00Z");
        } finally { PauseReference.release.countDown(); }
        pending.get(10, TimeUnit.SECONDS);
        client.perform(post("/api/admin/contests/9/operations/" + operationId + "/resume"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("APPLIED"));
        client.perform(get("/api/admin/contests/9")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.problems[0].problemId").value(8));
    }

    @Test
    void twoContestsUsingTheSameOperationIdReceiveAcceptanceAndAStableConflict() throws Exception {
        db.update("""
                INSERT INTO oj_contest (id,title,description,scoring_mode,status,start_at,end_at,
                    registration_start_at,registration_end_at,problems_public,created_by,created_at,updated_at)
                SELECT 10,title,description,scoring_mode,status,start_at,end_at,
                    registration_start_at,registration_end_at,problems_public,created_by,created_at,updated_at
                FROM oj_contest WHERE id=9
                """);
        db.update("""
                INSERT INTO oj_contest_problem (contest_id,problem_id,order_index,score,created_at,updated_at)
                SELECT 10,problem_id,order_index,score,created_at,updated_at FROM oj_contest_problem WHERE contest_id=9
                """);
        Collision.barrier = new CyclicBarrier(2);
        Collision.arrivals.set(0);
        db.execute("CREATE TRIGGER collide BEFORE INSERT ON oj_contest_operation FOR EACH ROW CALL '"
                + Collision.class.getName() + "'");
        String key = "00000000-0000-0000-0000-000000000009";
        var first = authenticated(() -> client.perform(post("/api/admin/contests/9/publish").header("Idempotency-Key", key))
                .andReturn().getResponse().getStatus());
        var second = authenticated(() -> client.perform(post("/api/admin/contests/10/publish").header("Idempotency-Key", key))
                .andReturn().getResponse().getStatus());
        assertThat(java.util.List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(202, 409);
    }

    private <T> CompletableFuture<T> authenticated(java.util.concurrent.Callable<T> action) {
        return CompletableFuture.supplyAsync(() -> {
            AuthContext.bind(new CurrentUser(1L, "teacher", "Teacher", UserRole.TEACHER));
            try { return action.call(); }
            catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
            finally { AuthContext.clear(); }
        });
    }

    public static class PauseReference implements Trigger {
        static CountDownLatch entered;
        static CountDownLatch release;
        public void fire(Connection connection, Object[] previous, Object[] inserted) throws SQLException {
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new SQLException("Database fault fixture timed out");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new SQLException("Database fault fixture interrupted", interrupted);
            }
        }
    }

    public static class Collision implements Trigger {
        static CyclicBarrier barrier;
        static final java.util.concurrent.atomic.AtomicInteger arrivals = new java.util.concurrent.atomic.AtomicInteger();
        public void fire(Connection connection, Object[] previous, Object[] inserted) throws SQLException {
            // H2 can invoke BEFORE INSERT again after waiting for a competing unique-key writer.
            if (arrivals.incrementAndGet() > 2) return;
            try { barrier.await(10, TimeUnit.SECONDS); }
            catch (Exception failure) { throw new SQLException("Competing request fixture did not arrive", failure); }
        }
    }
}
