package com.example.problem.ai.task;

import com.example.common.properties.AiGenerationProperties;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.example.problem.ai.AiInvocation;
import com.example.problem.mapper.AiGenerationLogMapper;
import com.example.problem.mapper.AiTaskMapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import com.example.problem.ai.ProblemStage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

/** Dedicated InnoDB schema with ai-task-schema.sql, oj_ai_problem_generation and oj_ai_generation_call. */
@EnabledIfEnvironmentVariable(named = "OJ_STAGE_MYSQL_URL", matches = "jdbc:mysql:.+")
class ProblemStagesMySqlTests {
    private final DriverManagerDataSource source = new DriverManagerDataSource(System.getenv("OJ_STAGE_MYSQL_URL"),
            System.getenv("OJ_STAGE_MYSQL_USER"), System.getenv("OJ_STAGE_MYSQL_PASSWORD"));
    private final JdbcTemplate db = new JdbcTemplate(source);
    private final DataSourceTransactionManager manager = new DataSourceTransactionManager(source);

    private AiTaskStore store() {
        try {
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setMapperLocations(new ClassPathResource("mapper/AiGenerationLogMapper.xml"),
                    new ClassPathResource("mapper/AiTaskMapper.xml"));
            var sessions = new SqlSessionTemplate(factory.getObject());
            return new AiTaskStore(sessions.getMapper(AiTaskMapper.class), sessions.getMapper(AiGenerationLogMapper.class),
                    new AiGenerationProperties(), new AiTaskProperties(), manager, new JsonMapper());
        } catch (Exception e) {
            throw new IllegalStateException("Cannot create AI task mappers", e);
        }
    }

    private void seed(String id) {
        db.update("""
                INSERT INTO oj_ai_problem_generation(id,user_id,status,stage,topic_hint,difficulty,
                    target_languages,requested_test_count,request_hash,created_at)
                VALUES (?,11,'QUEUED','QUEUED','array test','MEDIUM','CPP17',8,'same',NOW())
                """, id);
        db.update("""
                INSERT INTO oj_ai_task(id,kind,state,deadline_at,user_id,root_id)
                VALUES (?,'PROBLEM','READY',NOW()+INTERVAL 5 MINUTE,11,?)
                """, id, id);
    }

    // Runs only in a separate test JVM. Exit inside the request to skip the worker's normal return path.
    public static void main(String[] args) {
        var test = new ProblemStagesMySqlTests();
        var store = test.store();
        var claim = java.util.Objects.requireNonNull(store.claim(args[0]));
        if (args[1].equals("before")) return;
        store.model(claim, "GENERATE", () -> {
            var fact = new ProblemStage("problem_draft","COMPLETED",1797000000000L,45,null,null,null,null,null);
            String checkpoint = """
                    {"version":1,"artifacts":{"problem_draft":{"input":"%s","output":"%s","value":{"fixture":1}}}}
                    """.formatted("a".repeat(64), "b".repeat(64));
            AiInvocation.current().onProgress().accept(List.of(fact), checkpoint);
            System.exit(17);
            return true;
        });
    }

    @Test
    void restartBeforeAndAfterDispatchRespectsThePaidBoundary() throws Exception {
        String id = "apg_" + UUID.randomUUID();
        String child = "apg_" + UUID.randomUUID();
        try {
            seed(id);
            for (String phase : List.of("before", "after")) {
                var worker = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(),
                        "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                        getClass().getName(), id, phase).inheritIO().start();
                assertThat(worker.waitFor(30, TimeUnit.SECONDS)).isTrue();
                assertThat(worker.exitValue()).isEqualTo(phase.equals("before") ? 0 : 17);
                String owner = db.queryForObject("SELECT owner FROM oj_ai_task WHERE id=?", String.class, id);
                db.update("UPDATE oj_ai_task SET lease_until=NOW()-INTERVAL 1 SECOND WHERE id=?", id);
                var restarted = store();
                restarted.recoverExpired();
                assertThat(db.queryForObject("SELECT state FROM oj_ai_task WHERE id=?", String.class, id))
                        .isEqualTo(phase.equals("before") ? "READY" : "UNCERTAIN");
                assertThat(db.queryForObject("SELECT generation_calls FROM oj_ai_task WHERE id=?", Integer.class, id))
                        .isEqualTo(phase.equals("before") ? 0 : 1);
                int attempt = phase.equals("before") ? 1 : 2;
                var stale = new AiTaskClaim(id, "PROBLEM", owner, attempt, attempt);
                assertThatThrownBy(() -> restarted.write(stale, () -> { throw new AssertionError(); }))
                        .isInstanceOf(AiTaskStore.StaleClaimException.class);
            }
            assertThat(store().claim(id)).isNull();
            assertThat(store().resumeCandidateCount(id)).isOne();
            seed(child);
            new TransactionTemplate(manager).executeWithoutResult(tx -> store().linkRetry(id, child, "manual", "checked"));
            assertThat(store().resumeCandidateCount(child)).isOne();
            assertThat(store().problemStages(child)).isEmpty();
            var next = store().claim(child);
            store().model(next, "GENERATE", () -> {
                assertThat(AiInvocation.current().checkpoint().prior()).contains("problem_draft");
                return true;
            });
            assertThat(store().execution(child).generationCalls()).isOne();
        } finally {
            for (String key : List.of(child, id)) {
                db.update("DELETE FROM oj_ai_generation_call WHERE generation_id=?", key);
                db.update("DELETE FROM oj_ai_task WHERE id=?", key);
                db.update("DELETE FROM oj_ai_problem_generation WHERE id=?", key);
            }
        }
    }

    @Test
    void concurrentClaimantsCannotDoubleSendAndRollbackCannotLeakACompletedStage() throws Exception {
        var id = "apg_" + UUID.randomUUID();
        var claim = new AiTaskClaim(id, "PROBLEM", UUID.randomUUID().toString(), 1, 1);
        db.update("""
                INSERT INTO oj_ai_task(id,kind,state,attempts,owner,fencing_token,lease_until,deadline_at)
                VALUES (?,'PROBLEM','CLAIMED',1,?,1,NOW()+INTERVAL 1 MINUTE,NOW()+INTERVAL 2 MINUTE)
                """, id, claim.owner());
        try {
            var calls = new AtomicInteger();
            var stage = new ProblemStage("problem_draft","COMPLETED",1797000000000L,45,null,null,null,null,null);
            var gate = new CountDownLatch(1);
            java.util.concurrent.Callable<Boolean> invoke = () -> {
                gate.await(5, TimeUnit.SECONDS);
                try {
                    return store().model(claim, "GENERATE", () -> {
                        calls.incrementAndGet();
                        AiInvocation.current().stages().add(stage);
                        return true;
                    });
                } catch (AiTaskBudgetExceededException exhausted) {
                    return false;
                }
            };
            try (var workers = Executors.newFixedThreadPool(2)) {
                var a = workers.submit(invoke);
                var b = workers.submit(invoke);
                gate.countDown();
                assertThat(a.get(15, TimeUnit.SECONDS)).isNotEqualTo(b.get(15, TimeUnit.SECONDS));
            }
            assertThat(calls).hasValue(1);
            var tx = new TransactionTemplate(manager);
            tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
            tx.executeWithoutResult(status -> {
                assertThat(db.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
                store().model(claim, "DETERMINISTIC_REPAIR", () -> {
                    AiInvocation.current().stages().add(stage);
                    return true;
                });
                assertThat(store().problemStages(id)).hasSize(2);
                status.setRollbackOnly();
            });
            assertThat(store().problemStages(id)).containsExactly(stage.view(1, 1));
        } finally {
            db.update("DELETE FROM oj_ai_generation_call WHERE generation_id=?", id);
            db.update("DELETE FROM oj_ai_task WHERE id=?", id);
        }
    }
}
