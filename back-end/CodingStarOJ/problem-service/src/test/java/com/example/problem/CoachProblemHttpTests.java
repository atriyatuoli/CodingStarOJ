package com.example.problem;

import com.example.common.contest.ContestFactsDirectory;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.enums.Language;
import com.example.problem.domain.LocalProblemEvaluationDirectory;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Set;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes=ProblemApplication.class, properties={
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:coach-problem;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.sql.init.mode=always", "spring.sql.init.schema-locations=classpath:problem-test-schema.sql",
        "problem.evaluation-change.relay-enabled=false",
        "ai.dispatch.publisher-enabled=false", "ai.dispatch.consumer-enabled=false", "ai.dispatch.worker-enabled=false",
        "judge.max-concurrent-jobs=1", "service.internal.coach-token=fixture-coach-token"})
@AutoConfigureMockMvc
class CoachProblemHttpTests {
    @Autowired MockMvc client;
    @Autowired JdbcTemplate database;
    @MockitoBean ContestFactsDirectory contests;
    @Autowired com.example.problem.service.ProblemService catalog;
    @Autowired tools.jackson.databind.ObjectMapper json;
    @MockitoBean org.springframework.cache.CacheManager cache;
    @MockitoBean SandboxExecutionService sandbox;
    @Autowired LocalProblemEvaluationDirectory evaluations;
    @Autowired com.example.clients.judge.SandboxSlots slots;
    private static final String TASK = "11111111-1111-4111-8111-111111111111";
    private static volatile String permissionDigest;
    private static volatile int permissionStatus;
    private static volatile Runnable submissionRead;
    private static volatile String version;
    private static final HttpServer submissions = startSubmissionOwner();

    @DynamicPropertySource static void owners(DynamicPropertyRegistry registry) {
        registry.add("submission-service.base-url", () -> "http://127.0.0.1:" + submissions.getAddress().getPort());
        registry.add("submission-service.token", () -> "fixture-problem-token");
        registry.add("coach-service.base-url", () -> "http://127.0.0.1:" + submissions.getAddress().getPort());
        registry.add("coach-service.token", () -> "fixture-problem-token");
    }
    @AfterAll static void close() { submissions.stop(0); }

    private static HttpServer startSubmissionOwner() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/internal/coach/submissions/101", exchange -> {
                submissionRead.run();
                boolean allowed = "GET".equals(exchange.getRequestMethod()) && "userId=11".equals(exchange.getRequestURI().getQuery())
                        && "oj-problem".equals(exchange.getRequestHeaders().getFirst("X-Internal-Caller"))
                        && "fixture-problem-token".equals(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
                byte[] bytes = ("""
                        {"code":200,"data":{"userId":11,"problemId":7,"evaluationVersion":%s,"sourceCode":"student","language":"CPP17"}}
                        """.formatted(versionJson())).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(allowed ? 200 : 403, bytes.length);
                try (var output = exchange.getResponseBody()) { output.write(bytes); }
            });
            server.createContext("/internal/coach/runs/" + TASK + "/permission", exchange -> {
                if (permissionStatus == 0) { exchange.close(); return; }
                boolean authenticated = "GET".equals(exchange.getRequestMethod())
                        && "oj-problem".equals(exchange.getRequestHeaders().getFirst("X-Internal-Caller"))
                        && "fixture-problem-token".equals(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
                byte[] bytes = """
                        {"code":200,"data":{"taskId":"%s","userId":11,"submissionId":101,"problemId":7,
                        "evaluationVersion":%s,"inputDigest":"%s"}}
                        """.formatted(TASK, versionJson(), permissionDigest).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(authenticated ? permissionStatus : 401, bytes.length);
                try (var output = exchange.getResponseBody()) { output.write(bytes); }
            });
            server.start();
            return server;
        } catch (java.io.IOException error) { throw new ExceptionInInitializerError(error); }
    }

    @BeforeEach void setUp() {
        permissionDigest = "7bd7df1a31049cd71ae13cd2097a04efad83aa634963236227cec39eef3a2588";
        permissionStatus = 200;
        submissionRead = () -> {};
        when(cache.getCache(anyString())).thenReturn(new org.springframework.cache.support.NoOpCache("coach-test"));
        database.update("DELETE FROM oj_test_case");
        database.update("DELETE FROM oj_problem_solution");
        database.update("DELETE FROM oj_problem_contest_use");
        database.update("DELETE FROM oj_problem");
        database.update("""
                INSERT INTO oj_problem(id,problem_key,title,description,input_description,output_description,
                    sample_input,sample_output,constraints_text,time_limit_ms,memory_limit_mb,supported_languages,
                    archived,publication_status,created_at,updated_at)
                VALUES(7,'sum','Sum','Add two integers','Two integers','An integer','2 3','5','',1000,128,'CPP17',
                    false,'PUBLISHED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """);
        database.update("""
                INSERT INTO oj_problem_solution(id,problem_id,language,source_code,version,active,created_at,updated_at)
                VALUES(1,7,'CPP17','private reference',1,true,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """);
        when(contests.hiddenProblemIds(List.of(7L))).thenReturn(Set.of());
    }

    private static String versionJson() {
        return version == null ? "null" : "\"" + version + "\"";
    }

    @Test void distanceProbesNeedExactMaterialAndBoundVersion() throws Exception {
        database.update("UPDATE oj_problem SET title=?,statement_content=?,sample_input=?,sample_output='3'",
                "最近的两个最小值","给定长度为 n 的正整数数组，保证全局最小值至少出现两次。求两个全局最小值所在下标的最短距离。第一行输入 n（2 ≤ n ≤ 200000），第二行输入 n 个空格分隔的整数（1 至 1000000000）。输出一个整数，表示最短距离。","4\n1 2 2 1");
        database.update("""
                INSERT INTO oj_test_case(problem_id,case_index,input_data,expected_output,sample,created_at)
                VALUES(7,1,'2 3','5',false,CURRENT_TIMESTAMP)
                """);
        version = evaluations.capture("sum").evaluationVersion();
        var route = authenticated(get("/internal/coach/problems/7").param("userId","11"));
        client.perform(route).andExpect(jsonPath("$.data.distanceVersion").value(version));
        String input = "6\n1 2 1 1 2 1";
        permissionDigest = cn.hutool.crypto.digest.DigestUtil.sha256Hex(input);
        var request = authenticated(post("/internal/coach/problems/7/verify").contentType("application/json")
                .content(json.writeValueAsBytes(java.util.Map.of("submissionId",101,"userId",11,"input",input,"taskId",TASK))));
        output(program("student", Language.CPP17), "2");
        output(program("private reference", Language.CPP17), "1");
        client.perform(request).andExpect(jsonPath("$.data.expectedOutput").value("1"));
        database.update("UPDATE oj_problem SET title='other'");
        client.perform(route).andExpect(jsonPath("$.data.distanceVersion").doesNotExist());
        client.perform(request).andExpect(jsonPath("$.data.expectedOutput").doesNotExist());
    }

    @Test void onlyCurrentlyVisibleStatementsAreDisclosed() throws Exception {
        var route = authenticated(get("/internal/coach/problems/7").param("userId","11"));
        client.perform(route).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.statement", org.hamcrest.Matchers.containsString("Add two integers")))
                .andExpect(jsonPath("$.data.sourceCode").doesNotExist());
        when(contests.hiddenProblemIds(List.of(7L))).thenReturn(Set.of(7L));
        client.perform(route).andExpect(status().isNotFound());
        when(contests.hiddenProblemIds(List.of(7L))).thenReturn(Set.of());
        database.update("UPDATE oj_problem SET publication_status='DRAFT'");
        client.perform(route).andExpect(status().isNotFound());
        database.update("UPDATE oj_problem SET publication_status='PUBLISHED',archived=true");
        client.perform(route).andExpect(status().isNotFound());
        database.update("UPDATE oj_problem SET archived=false");
        database.update("UPDATE oj_problem_solution SET active=false");
        client.perform(route).andExpect(status().isNotFound());
    }

    @Test void teachersSelectAssignmentsByOwnedDatabaseId() throws Exception {
        var listCache = new org.springframework.cache.concurrent.ConcurrentMapCache("problemList");
        listCache.put("admin-summary-v2", List.of(new com.example.pojo.vo.ProblemAdminSummaryVO()));
        when(cache.getCache("problemList")).thenReturn(listCache);
        var summary = json.valueToTree(catalog.listProblemsForManagement().getFirst());
        org.assertj.core.api.Assertions.assertThat(summary.path("domainId").asLong()).isEqualTo(7);
        var targets = authenticated(post("/internal/coach/problems/assignment-targets").contentType("application/json")
                .content("{\"problemIds\":[7,9]}"));
        client.perform(targets).andExpect(status().isOk()).andExpect(jsonPath("$.data.problemIds.length()").value(1))
                .andExpect(jsonPath("$.data.problemIds[0]").value(7))
                .andExpect(jsonPath("$.data.problems.length()").value(1))
                .andExpect(jsonPath("$.data.problems[0].id").value(7))
                .andExpect(jsonPath("$.data.problems[0].problemKey").value("sum"))
                .andExpect(jsonPath("$.data.problems[0].title").value("Sum"))
                .andExpect(jsonPath("$.data.problems[0].length()").value(3));
        when(contests.hiddenProblemIds(List.of(7L))).thenReturn(Set.of(7L));
        client.perform(targets).andExpect(status().isOk()).andExpect(jsonPath("$.data.problemIds").isEmpty())
                .andExpect(jsonPath("$.data.problems").isEmpty());
        when(contests.hiddenProblemIds(List.of(7L))).thenReturn(Set.of());
        database.update("UPDATE oj_problem_solution SET active=false WHERE problem_id=7");
        client.perform(targets).andExpect(status().isOk()).andExpect(jsonPath("$.data.problemIds").isEmpty())
                .andExpect(jsonPath("$.data.problems").isEmpty());
        database.update("UPDATE oj_problem_solution SET active=true WHERE problem_id=7");
        database.update("UPDATE oj_problem SET publication_status='DRAFT'");
        client.perform(targets).andExpect(status().isOk()).andExpect(jsonPath("$.data.problemIds").isEmpty())
                .andExpect(jsonPath("$.data.problems").isEmpty());
        database.update("UPDATE oj_problem SET publication_status='PUBLISHED',archived=true");
        client.perform(targets).andExpect(status().isOk()).andExpect(jsonPath("$.data.problemIds").isEmpty())
                .andExpect(jsonPath("$.data.problems").isEmpty());
    }

    private MockHttpServletRequestBuilder authenticated(MockHttpServletRequestBuilder request) {
        return request.header("X-Internal-Caller","oj-coach").header("X-Internal-Token","fixture-coach-token");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"JAVA21,1000,128", "PYTHON3,2000,256"})
    void comparesTheBoundStudentProgramWithEveryReferenceUsingJudgeWhitespaceRules(
            Language referenceLanguage, long timeLimitMs, long memoryLimitMb) throws Exception {
        var student = program("student", Language.CPP17);
        var reference = program("private reference", Language.CPP17);
        var second = program("second", referenceLanguage);
        database.update("""
                INSERT INTO oj_problem_solution(id,problem_id,language,source_code,version,active,created_at,updated_at)
                VALUES(2,7,?,'second',1,true,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, referenceLanguage.name());
        database.update("""
                INSERT INTO oj_test_case(problem_id,case_index,input_data,expected_output,sample,created_at)
                VALUES(7,1,'2 3','5',true,CURRENT_TIMESTAMP)
                """);
        version = evaluations.capture("sum").evaluationVersion();
        output(reference, "5\n");
        output(second, "5  \n", timeLimitMs, memoryLimitMb);
        output(student, "3\n");
        client.perform(verifyRequest()).andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(true))
                .andExpect(jsonPath("$.data.actualOutput").value("3\n")).andExpect(jsonPath("$.data.expectedOutput").value("5\n"));
        database.update("UPDATE oj_problem_solution SET active=false WHERE id=1");
        org.assertj.core.api.Assertions.assertThat(evaluations.capture("sum").evaluationVersion()).isNotEqualTo(version);
        client.perform(verifyRequest()).andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(true))
                .andExpect(jsonPath("$.data.expectedOutput").value("5\n"));
        output(student, "5 \n");
        client.perform(verifyRequest()).andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(false))
                .andExpect(jsonPath("$.data.actualOutput").value("5 \n"));
        output(second, "6", timeLimitMs, memoryLimitMb);
        client.perform(verifyRequest()).andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(false))
                .andExpect(jsonPath("$.data.actualOutput").value("5 \n")).andExpect(jsonPath("$.data.expectedOutput").doesNotExist());
        version = "a".repeat(64);
        client.perform(verifyRequest()).andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(false))
                .andExpect(jsonPath("$.data.actualOutput").value("5 \n")).andExpect(jsonPath("$.data.expectedOutput").doesNotExist());
    }

    @Test void missingLegalityProofOrUntrustedExecutionNeverCertifiesAnOutput() throws Exception {
        database.update("""
                INSERT INTO oj_test_case(problem_id,case_index,input_data,expected_output,sample,created_at)
                VALUES(7,1,'2 3','5',false,CURRENT_TIMESTAMP)
                """);
        version = evaluations.capture("sum").evaluationVersion();
        var student = program("student", Language.CPP17);
        output(student, "3\n");
        output(program("private reference", Language.CPP17), "5\n");
        client.perform(verifyRequest()).andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(false))
                .andExpect(jsonPath("$.data.actualOutput").value("3\n")).andExpect(jsonPath("$.data.expectedOutput").doesNotExist());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class),eq(student),anyString(),anyLong(),anyLong()))
                .thenReturn(new SandboxExecutionService.RunResult(false,false,false,0,0,2,1024,"fake","",false));
        client.perform(verifyRequest()).andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(false))
                .andExpect(jsonPath("$.data.actualOutput").doesNotExist());
    }

    private MockHttpServletRequestBuilder verifyRequest() {
        return authenticated(post("/internal/coach/problems/7/verify").contentType("application/json")
                .content(json.writeValueAsBytes(java.util.Map.of("submissionId",101,"userId",11,"input","2 3","taskId",TASK))));
    }

    @Test void missingExecutionAuthorityPreventsEvenTheFirstCompile() throws Exception {
        permissionStatus = 0;
        version = evaluations.capture("sum").evaluationVersion();
        client.perform(verifyRequest()).andExpect(status().isServiceUnavailable());
        org.mockito.Mockito.verifyNoInteractions(sandbox);
    }

    @Test void revokedWhileFetchingSubmissionCannotStartAndRevokedAfterCompileCannotRun() throws Exception {
        version = evaluations.capture("sum").evaluationVersion();
        submissionRead = () -> permissionStatus = 403;
        client.perform(verifyRequest()).andExpect(status().isForbidden());
        org.mockito.Mockito.verifyNoInteractions(sandbox);
        submissionRead = () -> {};
        permissionStatus = 200;
        var compiled = new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, null);
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class),eq(Language.CPP17),eq("student")))
                .thenAnswer(call -> {
                    permissionStatus = 403;
                    return new SandboxExecutionService.Compilation(true, compiled, null, null);
                });
        client.perform(verifyRequest()).andExpect(status().isForbidden()).andExpect(jsonPath("$.data.actualOutput").doesNotExist());
        org.mockito.Mockito.verify(sandbox,org.mockito.Mockito.never())
                .run(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString(),anyLong(),anyLong());
    }

    @Test void busySharedSandboxDeclinesCoachBeforeAWaitingJobCanStart() throws Exception {
        slots.call(() -> {
            var result = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try { return client.perform(verifyRequest()).andReturn().getResponse().getStatus(); }
                catch (Exception error) { throw new RuntimeException(error); }
            });
            org.assertj.core.api.Assertions.assertThat(result.get(2,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(429);
            return null;
        });
        org.mockito.Mockito.verifyNoInteractions(sandbox);
    }

    @Test void aRunForAnotherInputCannotUseThisPermission() throws Exception {
        version = evaluations.capture("sum").evaluationVersion();
        client.perform(authenticated(post("/internal/coach/problems/7/verify").contentType("application/json")
                .content(json.writeValueAsBytes(java.util.Map.of("submissionId",101,"userId",11,"input","9","taskId",TASK)))))
                .andExpect(status().isForbidden());
        org.mockito.Mockito.verifyNoInteractions(sandbox);
    }

    @Test void legacySubmissionWithoutAVersionStillRequiresPermissionForItsOwnProgram() throws Exception {
        version = null;
        output(program("student", Language.CPP17), "3\n");
        client.perform(verifyRequest()).andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(false))
                .andExpect(jsonPath("$.data.actualOutput").value("3\n")).andExpect(jsonPath("$.data.expectedOutput").doesNotExist());
    }

    @Test void invalidBodiesAreRejectedBeforeAnyExecutionAndTheCoachTokenCannotReadHiddenCases() throws Exception {
        for (String invalid : List.of("汉".repeat(342), "a\n".repeat(17), "a\u0000b")) {
            client.perform(authenticated(post("/internal/coach/problems/7/verify").contentType("application/json")
                    .content(json.writeValueAsBytes(java.util.Map.of("submissionId",101,"userId",11,"input",invalid,"taskId",TASK)))))
                    .andExpect(status().isBadRequest());
        }
        org.mockito.Mockito.verifyNoInteractions(sandbox);
        client.perform(authenticated(get("/internal/v1/problems/sum/facts"))).andExpect(status().isUnauthorized());
    }

    @Test void publicationDuringExecutionWithholdsAllResults() throws Exception {
        version = evaluations.capture("sum").evaluationVersion();
        var student = program("student", Language.CPP17);
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), eq(student), anyString(), anyLong(), anyLong()))
                .thenAnswer(call -> {
                    database.update("""
                            INSERT INTO oj_problem_contest_use(contest_id,problem_id,operation_id,state,contest_status,end_at,problems_public)
                            VALUES(9,7,'fixture','ACTIVE','PUBLISHED','2099-01-01',true)
                            """);
                    return new SandboxExecutionService.RunResult(false,false,false,0,0,2,1024,"3","",true);
                });
        client.perform(verifyRequest()).andExpect(status().isNotFound()).andExpect(jsonPath("$.data.actualOutput").doesNotExist());
    }

    private SandboxExecutionService.CompiledProgram program(String source, Language language) {
        var program = new SandboxExecutionService.CompiledProgram(language, source.getBytes(StandardCharsets.UTF_8), null);
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class),eq(language),eq(source)))
                .thenReturn(new SandboxExecutionService.Compilation(true, program, null, null));
        return program;
    }

    private void output(SandboxExecutionService.CompiledProgram program, String value) {
        output(program, value, 1000L, 128L);
    }

    private void output(SandboxExecutionService.CompiledProgram program, String value, long timeLimitMs, long memoryLimitMb) {
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class),eq(program),anyString(),eq(timeLimitMs),eq(memoryLimitMb)))
                .thenReturn(new SandboxExecutionService.RunResult(false,false,false,0,0,2,1024,value,"",true));
    }
}
