package com.example.server.contest;

import com.example.common.web.config.BrowserSecurityConfig;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.server.problem.LocalProblemEvaluationDirectory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = ProblemUseHttpTests.Application.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:problem-uses;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.sql.init.mode=never", "mybatis-plus.mapper-locations=classpath*:mapper/*.xml",
        "service.internal.caller-tokens.oj-contest=fixture-contest-token"})
@AutoConfigureMockMvc
class ProblemUseHttpTests {
    @Autowired private MockMvc client;
    @Autowired private JdbcTemplate db;
    @Autowired private com.example.server.service.ProblemService problems;

    @BeforeEach
    void setUp() {
        db.execute("DROP ALL OBJECTS");
        db.execute("""
                CREATE TABLE oj_problem (id BIGINT PRIMARY KEY, problem_key VARCHAR(64), title VARCHAR(255),
                  archived BOOLEAN, publication_status VARCHAR(20), supported_languages VARCHAR(80),
                  difficulty VARCHAR(16), statement_format VARCHAR(16), statement_content TEXT, description TEXT,
                  input_description TEXT, output_description TEXT, sample_input TEXT, sample_output TEXT,
                  constraints_text TEXT, time_limit_ms BIGINT, memory_limit_mb BIGINT, next_case_index INT,
                  created_at TIMESTAMP, updated_at TIMESTAMP, evaluation_change_sequence BIGINT DEFAULT 0)
                """);
        db.execute("CREATE TABLE oj_problem_solution (id BIGINT PRIMARY KEY, problem_id BIGINT, active BOOLEAN)");
        db.execute("CREATE TABLE oj_test_case (id BIGINT PRIMARY KEY, problem_id BIGINT, sample BOOLEAN)");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("problem-use-schema.sql"),
                new org.springframework.core.io.ClassPathResource("problem-evaluation-change-schema.sql")).execute(db.getDataSource());
        db.update("INSERT INTO oj_problem (id,problem_key,title,archived,publication_status,supported_languages) VALUES (7,'sum','Sum',false,'PUBLISHED','CPP17')");
        db.update("INSERT INTO oj_problem_solution VALUES (1,7,true)");
        db.update("INSERT INTO oj_test_case VALUES (1,7,false)");
    }

    @Test
    void aContestCanDurablyPrepareAProblemUseWithoutReceivingHiddenData() throws Exception {
        client.perform(post("/internal/v1/problem-uses/9/prepare")
                        .header("X-Internal-Caller", "oj-contest")
                        .header("X-Internal-Token", "fixture-contest-token")
                        .contentType("application/json").content("""
                                {"operationId":"00000000-0000-0000-0000-000000000001","version":1,
                                 "contestStatus":"PUBLISHED","endAt":"2026-11-01T12:00:00",
                                 "requirement":"PUBLISHABLE","problemsPublic":false,"problemIds":[7]}
                                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("PREPARED"))
                .andExpect(jsonPath("$.data.version").value(1));
    }

    @Test
    void abortBeforeALatePreparePreventsTheOldCommandFromReviving() throws Exception {
        String command = """
                {"operationId":"00000000-0000-0000-0000-000000000001","version":1,
                 "contestStatus":"PUBLISHED","endAt":"2026-11-01T12:00:00",
                 "requirement":"PUBLISHABLE","problemsPublic":false,"problemIds":[7]}
                """;
        for (String action : new String[]{"abort", "prepare", "commit", "abort"}) {
            client.perform(post("/internal/v1/problem-uses/9/" + action)
                            .header("X-Internal-Caller", "oj-contest")
                            .header("X-Internal-Token", "fixture-contest-token")
                            .contentType("application/json").content(command))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("ABORTED"));
        }
    }

    @Test
    void evaluationBarrierRequiresServiceAuthenticationAndContainsOnlySequenceAndPendingCount() throws Exception {
        String path="/internal/v1/problem-uses/9/evaluation-barrier";
        client.perform(get(path)).andExpect(status().isUnauthorized());
        client.perform(get(path).header("X-Internal-Caller","oj-contest").header("X-Internal-Token","wrong"))
                .andExpect(status().isUnauthorized());
        client.perform(get(path).header("X-Internal-Caller","oj-contest").header("X-Internal-Token","fixture-contest-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.sequence").value(0))
                .andExpect(jsonPath("$.data.pending").value(0)).andExpect(jsonPath("$.data.plan").doesNotExist());
    }

    @Test
    void aPreparedUseProtectsMetadataUntilTheUncertainOperationIsResolved() throws Exception {
        aContestCanDurablyPrepareAProblemUseWithoutReceivingHiddenData();
        var management = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new com.example.server.controller.ProblemAdminController(problems, null, null))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        management.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/admin/problems/sum"))
                .andExpect(status().isConflict());
    }

    @Test
    void releasingAnEndedOrCancelledUseDoesNotRequireAnActiveReferenceSolution() throws Exception {
        db.update("UPDATE oj_problem_solution SET active=false WHERE problem_id=7");
        client.perform(post("/internal/v1/problem-uses/9/prepare")
                        .header("X-Internal-Caller", "oj-contest").header("X-Internal-Token", "fixture-contest-token")
                        .contentType("application/json").content("""
                                {"operationId":"00000000-0000-0000-0000-000000000001","version":1,
                                 "contestStatus":"CANCELLED","endAt":"2026-11-01T12:00:00",
                                 "requirement":"NONE","problemsPublic":true,"problemIds":[7]}
                                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("PREPARED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"hidden-cases", "active-solution", "problem"})
    void publicationRequiresBothHiddenCasesAndAnActiveReferenceSolution(String missing) throws Exception {
        if (missing.equals("hidden-cases")) db.update("DELETE FROM oj_test_case WHERE problem_id=7");
        else if (missing.equals("active-solution")) db.update("UPDATE oj_problem_solution SET active=false WHERE problem_id=7");
        else db.update("DELETE FROM oj_problem WHERE id=7");
        command(9, "prepare", 1, "PUBLISHED", "PUBLISHABLE", "REJECTED");
        command(9, "abort", 1, "PUBLISHED", "PUBLISHABLE", "ABORTED");
        command(9, "prepare", 1, "PUBLISHED", "PUBLISHABLE", "ABORTED");
    }

    @Test
    void duplicateAndStaleReceiptsCannotUndoACommittedUse() throws Exception {
        command(9, "prepare", 1, "PUBLISHED", "PUBLISHABLE", "PREPARED");
        command(9, "prepare", 1, "PUBLISHED", "PUBLISHABLE", "PREPARED");
        command(9, "commit", 1, "PUBLISHED", "PUBLISHABLE", "COMMITTED");
        command(9, "abort", 1, "PUBLISHED", "PUBLISHABLE", "COMMITTED");
        command(9, "prepare", 2, "CANCELLED", "NONE", "PREPARED");
        command(9, "commit", 2, "CANCELLED", "NONE", "COMMITTED");
        command(9, "prepare", 1, "PUBLISHED", "PUBLISHABLE", "SUPERSEDED");
    }

    @Test
    void twoContestsCanReserveTheSameProblemAndAbortingOneKeepsTheOthersProtection() throws Exception {
        command(9, "prepare", 1, "DRAFT", "USABLE", "PREPARED");
        command(9, "commit", 1, "DRAFT", "USABLE", "COMMITTED");
        command(10, "prepare", 2, "DRAFT", "USABLE", "PREPARED");
        command(10, "abort", 2, "DRAFT", "USABLE", "ABORTED");
        var management = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new com.example.server.controller.ProblemAdminController(problems, null, null))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        management.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/admin/problems/sum"))
                .andExpect(status().isConflict());
    }

    private void command(long contestId, String action, int version, String status, String requirement, String outcome) throws Exception {
        String body = """
                {"operationId":"00000000-0000-0000-0000-%012d","version":%d,
                 "contestStatus":"%s","endAt":"2026-11-01T12:00:00",
                 "requirement":"%s","problemsPublic":false,"problemIds":[7]}
                """.formatted(version, version, status, requirement);
        client.perform(post("/internal/v1/problem-uses/" + contestId + "/" + action)
                        .header("X-Internal-Caller", "oj-contest").header("X-Internal-Token", "fixture-contest-token")
                        .contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value(outcome));
    }

    @Configuration(proxyBeanMethods = false)
    @org.springframework.boot.test.context.TestComponent
    @EnableAutoConfiguration
    @ConfigurationPropertiesScan("com.example.common.properties")
    @ComponentScan({"com.example.common.web.internal", "com.example.server.problem.use"})
    @MapperScan("com.example.server.mapper")
    @Import({LocalProblemEvaluationDirectory.class, com.example.common.properties.JudgeProperties.class,
            BrowserSecurityConfig.class, GlobalExceptionHandler.class,
            com.example.server.service.impl.ProblemServiceImpl.class,
            com.example.server.service.impl.TestCaseIndexAllocatorImpl.class})
    static class Application {
        @Bean Clock clock() { return Clock.fixed(Instant.parse("2026-10-26T04:00:00Z"), ZoneId.of("Asia/Shanghai")); }
        @Bean com.example.server.service.ContestVisibilityService visibility(LocalProblemEvaluationDirectory evaluations,
                com.example.server.problem.use.LocalProblemUseDirectory uses) {
            com.example.common.contest.ContestFactsDirectory facts = new com.example.common.contest.ContestFactsDirectory() {
                public com.example.pojo.vo.ContestAdmissionVO admit(Long id, com.example.pojo.dto.ContestAdmissionDTO request) { throw new UnsupportedOperationException(); }
                public java.util.Set<Long> hiddenProblemIds(java.util.Collection<Long> ids) { return java.util.Set.of(); }
                public java.util.List<Long> protectingContestIds(Long id) { return java.util.List.of(); }
                public java.util.List<Long> affectedContestIds(Long id) { return java.util.List.of(); }
                public com.example.pojo.vo.ContestScoringContextVO scoringContext(Long id, Long problemId) { throw new UnsupportedOperationException(); }
            };
            return new com.example.server.service.impl.ContestVisibilityServiceImpl(facts, evaluations, (id, version, ids) -> { }, uses);
        }
    }
}
