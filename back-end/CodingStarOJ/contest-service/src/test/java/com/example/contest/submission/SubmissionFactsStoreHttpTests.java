package com.example.contest.submission;

import com.example.submission.facts.LocalSubmissionFactsDirectory;
import com.example.submission.facts.SubmissionFactsController;
import com.example.submission.facts.SubmissionSnapshotStore;

import com.example.common.properties.JudgeProperties;
import com.example.common.web.config.BrowserSecurityConfig;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.submission.mapper.SubmissionFactsMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Clock;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real mapper SQL through authenticated HTTP; only submission-owned tables exist. */
@SpringBootTest(classes = SubmissionFactsStoreHttpTests.Application.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:submission-facts;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.sql.init.mode=never", "management.endpoint.health.group.readiness.include=readinessState",
        "service.internal.caller-tokens.oj-core=fixture-core-token"})
@AutoConfigureMockMvc
class SubmissionFactsStoreHttpTests {
    @Autowired private MockMvc client;
    @Autowired private JdbcTemplate database;

    @BeforeEach
    void setUp() {
        database.execute("DROP TABLE IF EXISTS oj_judge_task");
        database.execute("DROP TABLE IF EXISTS oj_submission");
        database.execute("""
                CREATE TABLE oj_submission (
                  id BIGINT PRIMARY KEY, user_id BIGINT DEFAULT 11, problem_id BIGINT DEFAULT 7,
                  contest_id BIGINT DEFAULT 3, status VARCHAR(32) DEFAULT 'FINISHED',
                  verdict VARCHAR(32) DEFAULT 'ACCEPTED', score BIGINT DEFAULT 100,
                  rejudge_round BIGINT DEFAULT 2, created_at TIMESTAMP DEFAULT '2026-10-23 10:30:00',
                  test_submission BOOLEAN DEFAULT FALSE, language VARCHAR(32) DEFAULT 'CPP17', source_code VARCHAR(1000000))
                """);
        database.execute("CREATE TABLE oj_judge_task (submission_id BIGINT, evaluation_round BIGINT, state VARCHAR(32))");
        database.execute("""
                INSERT INTO oj_submission (id, verdict, created_at, source_code) VALUES
                (1, 'WRONG_ANSWER', '2026-10-23 10:05:00', 'private-wrong-source'),
                (2, 'ACCEPTED', '2026-10-23 10:10:00', 'private-correct-source')
                """);
        database.execute("INSERT INTO oj_submission (id,user_id,problem_id,created_at) VALUES (3,12,8,'2026-10-23 10:20:00')");
        database.execute("INSERT INTO oj_submission (id,test_submission,created_at) VALUES (4,TRUE,'2026-10-23 10:15:00')");
        database.execute("INSERT INTO oj_submission (id,contest_id,problem_id) VALUES (5,NULL,10)");
        database.execute("INSERT INTO oj_submission (id,created_at) VALUES (6,'2026-10-23 11:00:00')");
        database.execute("INSERT INTO oj_submission (id,created_at) VALUES (7,'2026-10-23 10:25:00')");
        database.execute("INSERT INTO oj_submission (id,status,verdict) VALUES (8,'WAITING_DISPATCH','PENDING')");
        database.execute("INSERT INTO oj_judge_task VALUES (2,1,'RUNNING'), (7,2,'RETRY_WAIT')");
    }

    @Test
    void realSqlHonorsTheUserHistoryLimitAndExplicitMissingSummaryIds() throws Exception {
        facts("solved", "{\"userId\":11,\"problemIds\":[7,8,10]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.solvedProblemIds.length()").value(2))
                .andExpect(jsonPath("$.data.solvedProblemIds", org.hamcrest.Matchers.containsInAnyOrder(7, 10)));
        facts("wrong-samples", "{\"problemId\":7,\"limit\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.samples.length()").value(1))
                .andExpect(jsonPath("$.data.samples[0].submissionId").value(1));
        facts("summaries", "{\"submissionIds\":[1,2,999]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.found.length()").value(2))
                .andExpect(jsonPath("$.data.missingIds[0]").value(999))
                .andExpect(jsonPath("$.data.found[0].sourceCode").doesNotExist());
    }

    @Test
    void oneVersionUsesTheRightOpenWindowExcludesTrialsAndCountsOnlyCurrentRoundTasks() throws Exception {
        facts("contest", """
                {"contestId":3,"startAt":"2026-10-23T10:00:00","endAt":"2026-10-23T11:00:00","offset":0}
                """)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalRows").value(5))
                .andExpect(jsonPath("$.data.pendingCount").value(2))
                .andExpect(jsonPath("$.data.rows[*].submissionId", org.hamcrest.Matchers.contains(1, 2, 3, 7, 8)))
                .andExpect(jsonPath("$.data.rows[1].evaluationPending").value(false))
                .andExpect(jsonPath("$.data.rows[3].evaluationPending").value(true))
                .andExpect(jsonPath("$.data.complete").value(true));
    }

    @Test
    void missingOrOversizedHistoricalSourceIsExplicitlyUnavailable() throws Exception {
        database.execute("UPDATE oj_submission SET source_code=NULL WHERE id=1");
        facts("wrong-samples", "{\"problemId\":7,\"limit\":1}").andExpect(status().isServiceUnavailable());
        database.execute("UPDATE oj_submission SET source_code=REPEAT('x',65537) WHERE id=1");
        facts("wrong-samples", "{\"problemId\":7,\"limit\":1}").andExpect(status().isServiceUnavailable());
    }

    private ResultActions facts(String path, String json) throws Exception {
        return client.perform(post("/internal/v1/submissions/facts/" + path)
                .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @ConfigurationPropertiesScan("com.example.common.properties")
    @ComponentScan("com.example.common.web.internal")
    @Import({JudgeProperties.class, BrowserSecurityConfig.class, GlobalExceptionHandler.class,
            LocalSubmissionFactsDirectory.class, SubmissionSnapshotStore.class, SubmissionFactsController.class})
    static class Application {
        @Bean MapperFactoryBean<SubmissionFactsMapper> factsMapper(SqlSessionFactory factory) {
            var bean = new MapperFactoryBean<>(SubmissionFactsMapper.class);
            bean.setSqlSessionFactory(factory);
            return bean;
        }
        @Bean Clock clock() { return Clock.systemUTC(); }
    }
}
