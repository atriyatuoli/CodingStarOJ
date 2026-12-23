package com.example.problem;

import com.example.common.web.auth.AuthContext;
import com.example.common.web.auth.CurrentUser;
import com.example.pojo.enums.UserRole;
import com.example.judge.api.SandboxExecutionService;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Browser task entry points with real persistence and a controlled external Agent. */
@SpringBootTest(classes = ProblemApplication.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:durable-ai;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.sql.init.mode=always", "spring.sql.init.schema-locations=classpath:problem-test-schema.sql,classpath:ai-task-schema.sql",
        "spring.cache.type=none", "problem.evaluation-change.relay-enabled=false",
        "ai.dispatch.publisher-enabled=false", "ai.dispatch.consumer-enabled=false", "ai.dispatch.worker-enabled=false",
        "ai.dispatch.poll-ms=100", "ai.dispatch.lease-ms=1000", "ai.dispatch.renew-ms=100", "ai.dispatch.retry-ms=100",
        "ai.dispatch.max-attempts=3",
        "ai-generation.agent-discovery-enabled=false", "ai-generation.agent-token=fixture-agent-token"})
@AutoConfigureMockMvc(addFilters = false)
class DurableAiTaskHttpTests {
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    private SandboxExecutionService sampleSandbox;

    private void stubEchoSamples() {
        doAnswer(call -> new SandboxExecutionService.Compilation(true,
                new SandboxExecutionService.CompiledProgram(call.getArgument(1), new byte[]{1}, "/work"), "", ""))
                .when(sampleSandbox).compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString());
        doAnswer(call -> new SandboxExecutionService.RunResult(false,false,false,0,0,1,1,
                call.getArgument(2), "", true)).when(sampleSandbox).run(
                any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
    }

    private void approveFirstDraft(String id) throws Exception {
        awaitStatus(id, "PROBLEM", "DRAFT_REVIEW", 120);
        assertThat(tasks.problemStages(id)).noneMatch(row -> "test_plan".equals(row.stage()));
        assertThat(tasks.problemStages(id)).filteredOn(row -> row.quality() != null && "COMPLETED".equals(row.status()))
                .extracting(row -> row.stage()).containsExactly("DRAFT_WAIT", "DRAFT_STD_BUILD", "DRAFT_STD_RUN",
                        "DRAFT_ALT_BUILD", "DRAFT_ALT_RUN");
        String path = "/api/admin/problem-generations/" + id;
        var details = client.perform(get(path)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.preview.references[0].sourceCode").isNotEmpty())
                .andExpect(jsonPath("$.data.preview.samples[0].inputData").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        var version = json.readTree(details).at("/data/version").asText();
        var approve = path + "/approve-draft";
        String valid = "{\"version\":\"" + version + "\",\"confirm\":true}";
        client.perform(post(approve).contentType("application/json").content(valid.replace(version, "stale")))
                .andExpect(jsonPath("$.code").value(409));
        client.perform(post(approve).contentType("application/json").content(valid))
                .andExpect(status().isAccepted());
        client.perform(get(path + "/review"))
                .andExpect(jsonPath("$.data.preview.approvedDraft").value(true))
                .andExpect(jsonPath("$.data.preview.references[0].sourceCode")
                        .value(json.readTree(details).at("/data/preview/references/0/sourceCode").asText()))
                .andExpect(jsonPath("$.data.preview.casePurposes").isEmpty());
        client.perform(post(approve).contentType("application/json").content(valid))
                .andExpect(jsonPath("$.code").value(409));
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
    }
    private static final AtomicInteger agentCalls = new AtomicInteger();
    private static volatile String lastModelBody;
    private static volatile int responseStatus = 503;
    private static volatile boolean extractSucceeds;
    private static volatile byte[] errorBody;
    private static volatile byte[] liveBody;
    private static volatile boolean blockResponseBody;
    private static volatile String mismatchedRequestId;
    private static volatile boolean mismatchGenerationOnly;
    private static volatile CountDownLatch entered = new CountDownLatch(1);
    private static volatile CountDownLatch release = new CountDownLatch(0);
    private static volatile CountDownLatch responded = new CountDownLatch(1);
    private static final HttpServer agent = agent();
    @org.springframework.test.context.bean.override.convention.TestBean(name = "cacheManager")
    private org.springframework.cache.CacheManager cacheManager;

    static org.springframework.cache.CacheManager cacheManager() {
        return new org.springframework.cache.support.NoOpCacheManager();
    }

    @Autowired private MockMvc client;
    @Autowired private ObjectMapper json;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate db;
    @Autowired private com.example.problem.ai.task.AiTaskStore tasks;
    @Autowired private com.example.problem.ai.task.AiRuntimeDiagnostics diagnostics;
    @Autowired private com.example.problem.ai.task.AiTaskProperties dispatch;
    @Autowired private com.example.common.properties.AiGenerationProperties generation;

    private static HttpServer agent() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/v1/problems/progress", exchange -> {
                try (exchange) {
                    byte[] body = liveBody;
                    if (body == null) { exchange.sendResponseHeaders(404, -1); return; }
                    exchange.getRequestHeaders().forEach((name, values) -> {
                        if (name.toLowerCase(java.util.Locale.ROOT).startsWith("x-ai-")) exchange.getResponseHeaders().put(name, values);
                    });
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.createContext("/", exchange -> {
                try {
                    lastModelBody = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    agentCalls.incrementAndGet();
                    exchange.getRequestHeaders().forEach((name, values) -> {
                        if (name.toLowerCase(java.util.Locale.ROOT).startsWith("x-ai-")) exchange.getResponseHeaders().put(name, values);
                    });
                    if (mismatchedRequestId != null && (!mismatchGenerationOnly || exchange.getRequestURI().getPath().endsWith("/generate"))) {
                        exchange.getResponseHeaders().set("X-AI-Request", mismatchedRequestId);
                    }
                    var gate = release;
                    if (blockResponseBody) exchange.sendResponseHeaders(200, 0);
                    entered.countDown();
                    try { gate.await(10, TimeUnit.SECONDS); }
                    catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
                    if (blockResponseBody) {
                        exchange.getResponseBody().write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    } else if (extractSucceeds && exchange.getRequestURI().getPath().endsWith("/extract")) {
                        byte[] body = """
                                {"inputSpec":{"lines":[{"repeat":"1","tokens":[{"type":"INT","min":0,"max":10}]}],
                                "maxTotalTokens":1,"maxBytes":64,"semanticRules":[]},"assumptions":[]}
                                """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                    } else if (errorBody != null) {
                        exchange.sendResponseHeaders(responseStatus, errorBody.length);
                        exchange.getResponseBody().write(errorBody);
                    } else exchange.sendResponseHeaders(responseStatus, -1);
                } finally {
                    exchange.close();
                    responded.countDown();
                }
            });
            server.start();
            return server;
        } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    @DynamicPropertySource
    static void agentEndpoint(DynamicPropertyRegistry properties) {
        properties.add("ai-generation.agent-base-url", () -> "http://127.0.0.1:" + agent.getAddress().getPort());
    }

    @BeforeEach void teacher() {
        dispatch.setWorkerEnabled(false);
        db.update("DELETE FROM oj_ai_task WHERE kind <> 'CONTROL'");
        db.update("DELETE FROM oj_ai_problem_generation");
        db.update("DELETE FROM oj_ai_test_input_candidate");
        db.update("DELETE FROM oj_ai_generation_call");
        db.update("DELETE FROM oj_ai_test_generation");
        db.update("DELETE FROM oj_problem");
        db.update("""
                INSERT INTO oj_problem(problem_key,title,description,input_description,output_description,
                  sample_input,sample_output,constraints_text,time_limit_ms,memory_limit_mb,supported_languages,created_at,updated_at)
                VALUES ('ai-fixture','Sum','Sum integers','One integer','One integer','1','1','0 <= n <= 10',1000,256,
                  'CPP17',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """);
        AuthContext.bind(new CurrentUser(11L, "teacher", "Teacher", UserRole.TEACHER));
        agentCalls.set(0);
        lastModelBody = null;
        responseStatus = 503;
        extractSucceeds = false;
        errorBody = null;
        liveBody = null;
        blockResponseBody = false;
        mismatchedRequestId = null;
        mismatchGenerationOnly = false;
        entered = new CountDownLatch(1);
        release = new CountDownLatch(0);
        responded = new CountDownLatch(1);
    }

    @AfterEach void clearIdentity() throws InterruptedException {
        release.countDown();
        if (entered.getCount() == 0) responded.await(5, TimeUnit.SECONDS);
        dispatch.setWorkerEnabled(false);
        generation.setTimeoutSeconds(750);
        dispatch.setMaxManualRetries(3);
        AuthContext.clear();
    }

    @AfterAll static void stopAgent() { agent.stop(0); }

    @Test
    void generationHistoryPagesAreOwnerScopedAndStableAcrossTimestampTies() throws Exception {
        for (int index = 1; index <= 12; index++) {
            db.update("""
                    INSERT INTO oj_ai_problem_generation
                    (id, user_id, status, stage, topic_hint, difficulty, target_languages, requested_test_count,
                     request_hash, package_json, created_at)
                    VALUES (?, ?, 'QUEUED', 'QUEUED', 'topic', 'MEDIUM', 'CPP17', 8, 'hash', 'private', '2026-01-01')
                    """, "task-%02d".formatted(index), index == 12 ? 12L : 11L);
        }
        String path = "/api/admin/problem-generations";
        client.perform(get(path)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(10))
                .andExpect(jsonPath("$.data.items[0].generationId").value("task-11"))
                .andExpect(jsonPath("$.data.items[9].generationId").value("task-02"))
                .andExpect(jsonPath("$.data.items[0].packageJson").doesNotExist())
                .andExpect(jsonPath("$.data.hasMore").value(true));
        client.perform(get(path).param("page", "2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].generationId").value("task-01"))
                .andExpect(jsonPath("$.data.hasMore").value(false));
    }

    @Test
    void explicitModelProbePreservesTheAgentsRateLimit() throws Exception {
        responseStatus = 429;
        client.perform(post("/api/admin/problem-generations/probe"))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value(429));
        assertThat(agentCalls).hasValue(1);
    }

    @ParameterizedTest
    @CsvSource({"valid,true", "forbidden,false", "revision,false", "identity,false"})
    void knownRetrievalOnAnUncertainModelFailureIsAuditedWithoutCreatingCandidatesOrReplaying(String mode, boolean known) throws Exception {
        extractSucceeds = true;
        responseStatus = 502;
        errorBody = """
                {"error":"controlled model failure","_meta":{"retrieval":{"version":"milvus-bm25-v1",
                "mode":"BM25","status":"HIT","durationMs":0,"contextChars":30,
                "sources":[{"id":"kt_111111111111111111111111","title":"Safe title","source":"rules.md",
                "revision":"aaaaaaaaaaaaaaaa","score":1.0}]}}}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var body = (tools.jackson.databind.node.ObjectNode) json.readTree(errorBody);
        var retrieval = (tools.jackson.databind.node.ObjectNode) body.path("_meta").path("retrieval");
        if (mode.equals("forbidden")) retrieval.put("query", "PRIVATE_QUERY_SENTINEL");
        if (mode.equals("revision")) ((tools.jackson.databind.node.ObjectNode) retrieval.path("sources").get(0)).put("revision", "not-a-revision");
        if (mode.equals("identity")) { mismatchedRequestId = "unrelated-request"; mismatchGenerationOnly = true; }
        errorBody = json.writeValueAsBytes(body);
        String id = acceptInput();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "INPUT"));
        dispatch.setWorkerEnabled(true);
        awaitStatus(id, "INPUT", "UNCERTAIN");
        var response = client.perform(get("/api/test-case-generations/" + id))
                .andExpect(jsonPath("$.data.candidates").isEmpty());
        if (known) response.andExpect(jsonPath("$.data.knowledgeRetrieval.status").value("HIT"))
                .andExpect(jsonPath("$.data.knowledgeRetrieval.sources[0].revision").value("aaaaaaaaaaaaaaaa"));
        else response.andExpect(jsonPath("$.data.knowledgeRetrieval").doesNotExist());
        assertThat(agentCalls).hasValue(2);
    }

    @Test
    void aSuccessfulResponseForAnotherInvocationCannotBecomeACandidateOrStartTheNextStage() throws Exception {
        extractSucceeds = true;
        mismatchedRequestId = "1a82b8c4-9101-42d9-99f4-90812ff8caef";
        String id = acceptInput();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "INPUT"));
        dispatch.setWorkerEnabled(true);
        awaitStatus(id, "INPUT", "UNCERTAIN");
        assertThat(agentCalls).hasValue(1);
        client.perform(get("/api/test-case-generations/" + id))
                .andExpect(jsonPath("$.data.execution.specCalls").value(1))
                .andExpect(jsonPath("$.data.execution.generationCalls").value(0))
                .andExpect(jsonPath("$.data.execution.claimAttempts").value(1))
                .andExpect(jsonPath("$.data.candidates").isEmpty());
    }

    @Test
    void runtimeReadsOnlyPublicTaskMetadataAndHidesTheAdmissionRow() throws Exception {
        var emptyQueue = (java.util.Map<?, ?>) diagnostics.snapshot().get("handoff");
        assertThat(emptyQueue.containsKey("oldestCreatedAt")).isTrue();
        assertThat(emptyQueue.get("oldestCreatedAt")).isNull();
        String id = acceptInput();
        db.update("UPDATE oj_ai_task SET retry_reason='private reason' WHERE id=?", id);
        db.update("""
                INSERT INTO oj_ai_generation_call(generation_id,stage,raw_response,duration_ms,created_at)
                VALUES (?, 'SPEC', 'private content', 11, CURRENT_TIMESTAMP)
                """, id);

        assertThat(diagnostics.task("admission")).containsEntry("status", "NOT_FOUND");
        var snapshot = diagnostics.snapshot();
        assertThat(snapshot).containsKeys("states", "handoff", "recovery", "stageTimings");
        var detail = diagnostics.task(id);
        assertThat(detail).containsEntry("status", "FOUND");
        var execution = (java.util.Map<?, ?>) detail.get("execution");
        assertThat(execution.containsKey("lease_until")).isTrue();
        assertThat(json.writeValueAsString(detail)).contains(id, "SPEC")
                .doesNotContain("private reason", "private content");
    }

    @Test
    void theBusinessDeadlineCanExpireWhileWaitingForDispatchWithoutCallingTheAgent() throws Exception {
        String id = acceptInput();
        client.perform(get("/api/test-case-generations/" + id))
                .andExpect(jsonPath("$.data.execution.remainingMs").value(org.hamcrest.Matchers.greaterThan(0)))
                .andExpect(jsonPath("$.data.execution.elapsedMs")
                        .value(org.hamcrest.Matchers.greaterThanOrEqualTo(0)));
        db.update("UPDATE oj_ai_task SET deadline_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=?", id);
        dispatch.setWorkerEnabled(true);
        awaitStatus(id, "INPUT", "FAILED");
        client.perform(get("/api/test-case-generations/" + id))
                .andExpect(jsonPath("$.data.errorMessage").value("DEADLINE_EXCEEDED"))
                .andExpect(jsonPath("$.data.execution.remainingMs").value(0))
                .andExpect(jsonPath("$.data.execution.elapsedMs")
                        .value(org.hamcrest.Matchers.greaterThanOrEqualTo(0)))
                .andExpect(jsonPath("$.data.execution.generationCalls").value(0));
        assertThat(agentCalls).hasValue(0);
    }

    @ParameterizedTest
    @CsvSource({"GENERATOR_INVALID,true","GENERATOR_DUPLICATE,false"})
    void manualRetryAfterApprovalDispatchesOnlyNewTestPlan(String error, boolean legacy) throws Exception {
        String path = "/api/admin/problem-generations";
        var accepted = client.perform(post(path).contentType("application/json")
                        .content("{\"topicHint\":\"Shortest path\",\"testCaseCount\":10,\"targetLanguages\":[\"CPP17\"]}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(accepted).at("/data/generationId").asText();
        String draft = """
                {"problem":{"title":"Shortest path","samples":[{"inputData":"2","outputData":"2"}]},
                 "inputSpec":{"version":2},"validator":{"sourceCode":"validator-private"},
                 "review":{"pendingSandbox":true},"testCases":[],"solutionPlan":{"proof":"By induction"},
                 "solutions":[{"role":"PRIMARY","language":"CPP17","sourceCode":"original"},
                 {"role":"INDEPENDENT","language":"CPP17","sourceCode":"independent-private"}]}
                """;
        String version = cn.hutool.crypto.digest.DigestUtil.sha256Hex(draft);
        db.update("UPDATE oj_ai_problem_generation SET status='DRAFT_REVIEW',package_json=?,candidate_version=? WHERE id=?", draft, version, id);
        db.update("UPDATE oj_ai_task SET state='DONE',generation_calls=1 WHERE id=?", id);
        client.perform(post(path+"/"+id+"/approve-draft").contentType("application/json")
                .content("{\"version\":\"" + version + "\",\"confirm\":true}")).andExpect(status().isAccepted());
        if (legacy) db.update("DELETE FROM oj_ai_generation_call WHERE generation_id=? AND stage='APPROVED_PACKAGE_V1'", id);
        var failed = (tools.jackson.databind.node.ObjectNode)json.readTree(draft);
        failed.putObject("generatorPlan").put("sourceCode","rejected-generator");
        db.update("UPDATE oj_ai_problem_generation SET status='FAILED',error_message=?,package_json=?,candidate_version=NULL WHERE id=?",
                error,json.writeValueAsString(failed),id);
        db.update("UPDATE oj_ai_task SET state='FAILED',generation_calls=2,last_error=? WHERE id=?",error,id);
        client.perform(get(path+"/"+id+"/review")).andExpect(jsonPath("$.data.retryFromTests").value(true));
        String retried = client.perform(post(path+"/"+id+"/retry").header("Idempotency-Key","retry-tests")
                        .contentType("application/json").content("{\"reason\":\"check plan\",\"confirmPossibleCharge\":true}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String child = json.readTree(retried).at("/data/generationId").asText();
        client.perform(get(path+"/"+child+"/review")).andExpect(jsonPath("$.data.preview.approvedDraft").value(true))
                .andExpect(jsonPath("$.data.preview.references[0].sourceCode").value("original"));
        assertThat(tasks.approvedPackage(child)).contains("independent-private","validator-private").doesNotContain("rejected-generator");
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1,child,"PROBLEM"));
        release.countDown();
        dispatch.setWorkerEnabled(true);
        assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
        assertThat(json.readTree(lastModelBody).path("_phase").asText()).isEqualTo("tests");
        assertThat(json.readTree(lastModelBody).path("_testRetry").asText()).isEqualTo(error);
        assertThat(lastModelBody).contains("Shortest path").doesNotContain("independent-private","validator-private","rejected-generator");
        assertThat(agentCalls).hasValue(1);
    }

    @Test
    void approvalKeepsAnOwnerOnlyReadOnlySnapshotAfterFailure() throws Exception {
        String path = "/api/admin/problem-generations";
        var accepted = client.perform(post(path).contentType("application/json")
                        .content("{\"topicHint\":\"Snapshot after approval\",\"testCaseCount\":10,\"targetLanguages\":[\"CPP17\"]}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(accepted).at("/data/generationId").asText();
        path += "/" + id;
        String draft = """
                {"problem":{"title":"Sum","samples":[{"inputData":"2","outputData":"2"}]},
                 "solutionPlan":{"proof":"Simple"},"solutions":[
                 {"role":"PRIMARY","language":"CPP17","sourceCode":"original"},
                 {"role":"INDEPENDENT","language":"CPP17","sourceCode":"private"}]}
                """;
        String version = cn.hutool.crypto.digest.DigestUtil.sha256Hex(draft);
        db.update("UPDATE oj_ai_problem_generation SET status='DRAFT_REVIEW',package_json=?,candidate_version=? WHERE id=?", draft, version, id);
        db.update("UPDATE oj_ai_task SET state='DONE',generation_calls=1 WHERE id=?", id);
        client.perform(post(path + "/approve-draft").contentType("application/json")
                .content("{\"version\":\"" + version + "\",\"confirm\":true}")).andExpect(status().isAccepted());
        db.update("UPDATE oj_ai_problem_generation SET status='FAILED',package_json='{}' WHERE id=?", id);
        client.perform(get(path + "/review"))
                .andExpect(jsonPath("$.data.preview.approvedDraft").value(true))
                .andExpect(jsonPath("$.data.preview.references.length()").value(1))
                .andExpect(jsonPath("$.data.preview.references[0].sourceCode").value("original"));
        client.perform(get(path)).andExpect(jsonPath("$.data.preview").isEmpty());
        assertThat(tasks.problemStages(id)).isEmpty();
    }

    @Test
    void localChecksReplayProgressWithoutModelCallsOrHiddenContent() throws Exception {
        String accepted = client.perform(post("/api/admin/problem-generations").contentType("application/json")
                        .content("{\"topicHint\":\"Quality timeline\",\"testCaseCount\":10,\"targetLanguages\":[\"CPP17\"]}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(accepted).path("data").path("generationId").asText();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
        var claim = tasks.claim(id);
        try (var check = new com.example.problem.ai.task.QualityChecks(tasks, claim, 2)) {
            check.start(com.example.problem.ai.task.QualityChecks.Step.TEST_DATA_CHECK, 2);
            check.advance();
            client.perform(get("/api/admin/problem-generations/" + id))
                    .andExpect(jsonPath("$.data.stages[1].status").value("PROGRESS"))
                    .andExpect(jsonPath("$.data.stages[1].quality.completed").value(1))
                    .andExpect(jsonPath("$.data.stages[1].quality.total").value(2))
                    .andExpect(jsonPath("$.data.stages[1].quality.round").value(2));
            check.advance();
            check.finish();
        }
        assertThat(tasks.problemStages(id)).extracting(row -> row.status()).containsExactly("STARTED","PROGRESS","COMPLETED");
        assertThat(tasks.ownedProblemStatus(id,11L).eventCount()).isEqualTo(3);
        assertThat(tasks.execution(id).generationCalls()).isZero();
        assertThat(agentCalls).hasValue(0);
    }

    @Test
    void reviewFailureIsKnownAndRetainsOnlyUnaffectedCheckpoints() throws Exception {
        String accepted = client.perform(post("/api/admin/problem-generations").contentType("application/json")
                        .content("{\"topicHint\":\"Array boundaries\",\"testCaseCount\":10,\"targetLanguages\":[\"CPP17\"]}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(accepted).path("data").path("generationId").asText();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
        var claim = tasks.claim(id);
        var artifact = java.util.Map.of("input","a".repeat(64),"output","b".repeat(64),"value",java.util.Map.of());
        String saved = json.writeValueAsString(java.util.Map.of("version",1,"artifacts",
                java.util.Map.of("validator",artifact,"test_plan",artifact,"primary_solutions",artifact,"independent_solutions",artifact)));
        db.update("INSERT INTO oj_ai_generation_call(generation_id,stage,raw_response,created_at) VALUES (?,'RESUME_V1',?,CURRENT_TIMESTAMP)",id,saved);
        tasks.model(claim,"GENERATE",()->"ok");
        tasks.invalidateTargets(claim, java.util.List.of("TEST_CASES","SOLUTIONS"));
        var failure = new com.example.problem.ai.AiAgentCallException.ProblemFailure("review","REVIEW_ISSUE_TOO_LONG");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tasks.model(claim,"SEMANTIC_REVIEW",()->{throw failure;}))
                .isSameAs(failure);
        tasks.failed(claim,failure);
        client.perform(get("/api/admin/problem-generations/" + id))
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.errorMessage").value("AI:review:REVIEW_ISSUE_TOO_LONG"))
                .andExpect(jsonPath("$.data.execution.generationCalls").value(2))
                .andExpect(jsonPath("$.data.resumeCandidateCount").value(1));
        String remaining = db.queryForObject("SELECT raw_response FROM oj_ai_generation_call WHERE generation_id=? AND stage='RESUME_V1'",String.class,id);
        assertThat(remaining).contains("validator").doesNotContain("test_plan","primary_solutions","independent_solutions");
    }

    @Test
    void knowledgePointsAreValidatedAndPreservedOnRetry() throws Exception {
        String path = "/api/admin/problem-generations";
        db.update("INSERT INTO oj_knowledge_tag(code,category,display_name,active,created_at,updated_at) " +
                "VALUES ('TECHNIQUE_PREFIX_SUM','TECHNIQUE','前缀和',true,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        client.perform(post(path).contentType("application/json").content("{\"tagCodes\":[\"MISSING\"]}"))
                .andExpect(jsonPath("$.code").value(400));
        var response = client.perform(post(path).contentType("application/json")
                        .content("{\"tagCodes\":[\"technique_prefix_sum\",\"TECHNIQUE_PREFIX_SUM\"]}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(response).at("/data/generationId").asText();
        String query = "SELECT topic_hint FROM oj_ai_problem_generation WHERE id=?";
        String topic = db.queryForObject(query, String.class, id);
        assertThat(topic).containsOnlyOnce("前缀和");
        db.update("UPDATE oj_ai_task SET state='FAILED',last_error='AI_TASK_FAILED' WHERE id=?", id);
        db.update("UPDATE oj_ai_problem_generation SET status='FAILED',error_message='AI_TASK_FAILED' WHERE id=?", id);
        var retried = client.perform(post(path + "/" + id + "/retry").header("Idempotency-Key", "retry-tags")
                        .contentType("application/json").content("{\"reason\":\"Check samples\",\"confirmPossibleCharge\":true}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String child = json.readTree(retried).at("/data/generationId").asText();
        assertThat(db.queryForObject(query, String.class, child)).isEqualTo(topic);
        assertThat(db.queryForObject("SELECT tag_codes FROM oj_ai_problem_generation WHERE id=?", String.class, child))
                .isEqualTo("TECHNIQUE_PREFIX_SUM");
    }

    @ParameterizedTest
    @CsvSource({"AI_TASK_FAILED,0", "REF_JAVA21_PRIMARY_HIDDEN_TIME,2", "REF_CPP17_INDEPENDENT_SAMPLE_MISMATCH,2",
            "REF_C17_PRIMARY_BUILD_COMPILE,2", "REF_PYTHON3_INDEPENDENT_HIDDEN_TIME,2"})
    void failedProblemRetryDoesNotReplayRejectedArtifacts(String failure, int reusable) throws Exception {
        String path = "/api/admin/problem-generations";
        var body = client.perform(post(path).contentType("application/json")
                        .content("{\"topicHint\":\"Range majority query\",\"testCaseCount\":10,\"targetLanguages\":[\"CPP17\",\"JAVA21\",\"C17\",\"PYTHON3\"]}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(body).at("/data/generationId").asText();
        db.update("UPDATE oj_ai_task SET state='FAILED',last_error=? WHERE id=?", failure, id);
        db.update("UPDATE oj_ai_problem_generation SET status='FAILED',error_message=? WHERE id=?", failure, id);
        var entry = java.util.Map.of("input","a".repeat(64),"output","b".repeat(64),"value",java.util.Map.of());
        String saved = json.writeValueAsString(java.util.Map.of("version",1,"artifacts",java.util.Map.of(
                "problem_draft",entry, "primary_solutions",entry, "independent_solutions",entry, "test_plan",entry)));
        db.update("INSERT INTO oj_ai_generation_call(generation_id,stage,raw_response,created_at) VALUES (?,'RESUME_V1',?,CURRENT_TIMESTAMP)",id,saved);
        client.perform(get(path + "/" + id)).andExpect(jsonPath("$.data.retryable").value(true))
                .andExpect(jsonPath("$.data.targetLanguages[2]").value("C17"))
                .andExpect(jsonPath("$.data.targetLanguages[3]").value("PYTHON3"))
                .andExpect(jsonPath("$.data.resumeCandidateCount").value(reusable));
        String endpoint = path + "/" + id + "/retry";
        client.perform(post(endpoint).header("Idempotency-Key", "retry-failure").contentType("application/json")
                        .content("{\"reason\":\"Check samples\",\"confirmPossibleCharge\":false}"))
                .andExpect(jsonPath("$.code").value(422));
        var retried = client.perform(post(endpoint).header("Idempotency-Key", "retry-failure").contentType("application/json")
                        .content("{\"reason\":\"Check samples\",\"confirmPossibleCharge\":true}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String child = json.readTree(retried).at("/data/generationId").asText();
        assertThat(tasks.resumeCandidateCount(child)).isEqualTo(reusable);
        client.perform(get(path + "/" + id)).andExpect(jsonPath("$.data.execution.retryGenerationId").value(child));
        assertThat(agentCalls).hasValue(0);
    }

    @ParameterizedTest
    @CsvSource({"GENERATOR_DUPLICATE,2", "GENERATOR_INVALID,1"})
    void generatorRetryClearsAffectedArtifacts(String error, int remaining) throws Exception {
        String accepted = client.perform(post("/api/admin/problem-generations").contentType("application/json")
                        .content("{\"topicHint\":\"Array boundaries\",\"testCaseCount\":10,\"targetLanguages\":[\"CPP17\"]}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(accepted).path("data").path("generationId").asText();
        db.update("UPDATE oj_ai_task SET state='FAILED',last_error=? WHERE id=?", error, id);
        db.update("UPDATE oj_ai_problem_generation SET status='FAILED',error_message=? WHERE id=?", error, id);
        var artifact = java.util.Map.of("input","a".repeat(64),"output","b".repeat(64),"value",java.util.Map.of());
        String saved = json.writeValueAsString(java.util.Map.of("version",1,"artifacts",
                java.util.Map.of("problem_draft",artifact,"statement_samples",artifact,"test_plan",artifact)));
        db.update("INSERT INTO oj_ai_generation_call(generation_id,stage,raw_response,created_at) VALUES (?,'RESUME_V1',?,CURRENT_TIMESTAMP)",id,saved);
        client.perform(get("/api/admin/problem-generations/" + id + "/review"))
                .andExpect(jsonPath("$.data.retryable").value(true))
                .andExpect(jsonPath("$.data.resumeCandidateCount").value(remaining));
        String retried = client.perform(post("/api/admin/problem-generations/" + id + "/retry")
                        .header("Idempotency-Key","replace-plan").contentType("application/json")
                        .content("{\"reason\":\"Duplicate inputs\",\"confirmPossibleCharge\":true}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String child = json.readTree(retried).path("data").path("generationId").asText();
        String copy = db.queryForObject("SELECT raw_response FROM oj_ai_generation_call WHERE generation_id=? AND stage='RESUME_V1'",String.class,child);
        assertThat(copy).contains("problem_draft").doesNotContain("test_plan");
        assertThat(copy.contains("statement_samples")).isEqualTo(remaining == 2);
        assertThat(db.queryForObject("SELECT raw_response FROM oj_ai_generation_call WHERE generation_id=? AND stage='RESUME_V1'",String.class,id)).isEqualTo(saved);
        assertThat(agentCalls).hasValue(0);
    }

    @Test
    void anExplicitManualRetryCreatesANewAttemptAndRetainsTheUnknownOriginal() throws Exception {
        String accepted = client.perform(post("/api/admin/problem-generations").contentType("application/json")
                        .content("{\"topicHint\":\"Sum\",\"testCaseCount\":8,\"targetLanguages\":[\"CPP17\"]}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String original = json.readTree(accepted).path("data").path("generationId").asText();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, original, "PROBLEM"));
        dispatch.setWorkerEnabled(true);
        awaitStatus(original, "PROBLEM", "UNCERTAIN");
        dispatch.setWorkerEnabled(false);
        client.perform(post("/api/admin/problem-generations/" + original + "/retry")
                        .header("Idempotency-Key", "teacher-retry").contentType("application/json")
                        .content("{\"reason\":\"Checked provider outcome\",\"confirmPossibleCharge\":false}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(422));
        String retried = client.perform(post("/api/admin/problem-generations/" + original + "/retry")
                        .header("Idempotency-Key", "teacher-retry").contentType("application/json")
                        .content("{\"reason\":\"Checked provider outcome\",\"confirmPossibleCharge\":true}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String next = json.readTree(retried).path("data").path("generationId").asText();
        assertThat(next).isNotEqualTo(original);
        client.perform(get("/api/admin/problem-generations/" + original))
                .andExpect(jsonPath("$.data.status").value("UNCERTAIN"))
                .andExpect(jsonPath("$.data.execution.retryGenerationId").value(next));
        client.perform(get("/api/admin/problem-generations/" + next))
                .andExpect(jsonPath("$.data.status").value("QUEUED"))
                .andExpect(jsonPath("$.data.execution.parentGenerationId").value(original))
                .andExpect(jsonPath("$.data.execution.manualRetries").value(1))
                .andExpect(jsonPath("$.data.preview").isEmpty());
        client.perform(post("/api/admin/problem-generations/" + original + "/retry")
                        .header("Idempotency-Key", "teacher-retry").contentType("application/json")
                        .content("{\"reason\":\"Checked provider outcome\",\"confirmPossibleCharge\":true}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.generationId").value(next));
        client.perform(post("/api/admin/problem-generations/" + original + "/retry")
                        .header("Idempotency-Key", "different-retry").contentType("application/json")
                        .content("{\"reason\":\"Checked provider outcome\",\"confirmPossibleCharge\":true}"))
                .andExpect(status().isConflict());
        AuthContext.bind(new CurrentUser(22L, "other-teacher", "Other", UserRole.TEACHER));
        client.perform(post("/api/admin/problem-generations/" + original + "/retry")
                        .header("Idempotency-Key", "teacher-retry").contentType("application/json")
                        .content("{\"reason\":\"Checked provider outcome\",\"confirmPossibleCharge\":true}"))
                .andExpect(status().isNotFound());
        assertThat(agentCalls).hasValue(1);
    }

    @Test
    void inputRetryRequiresTheOwnerAndCostConsentAndDoesNotReuseOldCandidates() throws Exception {
        String original = acceptInput();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, original, "INPUT"));
        dispatch.setWorkerEnabled(true);
        awaitStatus(original, "INPUT", "UNCERTAIN");
        dispatch.setWorkerEnabled(false);
        String body = "{\"reason\":\"Original provider response was lost\",\"confirmPossibleCharge\":true}";
        dispatch.setMaxManualRetries(0);
        client.perform(post("/api/test-case-generations/" + original + "/retry").header("Idempotency-Key", "input-retry")
                .contentType("application/json").content(body)).andExpect(status().isTooManyRequests());
        dispatch.setMaxManualRetries(3);
        AuthContext.bind(new CurrentUser(11L, "student", "Student", UserRole.STUDENT));
        client.perform(post("/api/test-case-generations/" + original + "/retry").header("Idempotency-Key", "input-retry")
                .contentType("application/json").content(body)).andExpect(status().isForbidden());
        AuthContext.bind(new CurrentUser(11L, "teacher", "Teacher", UserRole.TEACHER));
        String accepted = client.perform(post("/api/test-case-generations/" + original + "/retry").header("Idempotency-Key", "input-retry")
                .contentType("application/json").content(body)).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String next = json.readTree(accepted).path("data").path("generationId").asText();
        client.perform(get("/api/test-case-generations/" + next))
                .andExpect(jsonPath("$.data.execution.parentGenerationId").value(original))
                .andExpect(jsonPath("$.data.execution.manualRetries").value(1))
                .andExpect(jsonPath("$.data.execution.specCalls").value(0))
                .andExpect(jsonPath("$.data.candidates").isEmpty());
        client.perform(post("/api/test-case-generations/" + original + "/save-draft").contentType("application/json")
                .content("{\"candidateIds\":[\"old-candidate\"]}")).andExpect(status().isConflict());
        assertThat(agentCalls).hasValue(1);
    }

    @Test
    void manualRetryChainKeepsEachIncomingReasonAndEachOriginalIdempotencyKey() throws Exception {
        String original = acceptInput();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, original, "INPUT"));
        dispatch.setWorkerEnabled(true);
        awaitStatus(original, "INPUT", "UNCERTAIN");
        dispatch.setWorkerEnabled(false);
        String first = retryInput(original, "first-retry", "Checked first provider call");
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, first, "INPUT"));
        dispatch.setWorkerEnabled(true);
        awaitStatus(first, "INPUT", "UNCERTAIN");
        dispatch.setWorkerEnabled(false);
        String second = retryInput(first, "second-retry", "Checked second provider call");
        client.perform(get("/api/test-case-generations/" + first))
                .andExpect(jsonPath("$.data.execution.retryReason").value("Checked first provider call"))
                .andExpect(jsonPath("$.data.execution.parentGenerationId").value(original))
                .andExpect(jsonPath("$.data.execution.retryGenerationId").value(second));
        client.perform(get("/api/test-case-generations/" + second))
                .andExpect(jsonPath("$.data.execution.retryReason").value("Checked second provider call"))
                .andExpect(jsonPath("$.data.execution.manualRetries").value(2));
        assertThat(retryInput(original, "first-retry", "Checked first provider call")).isEqualTo(first);
        assertThat(retryInput(first, "second-retry", "Checked second provider call")).isEqualTo(second);
        assertThat(agentCalls).hasValue(2);
    }

    private String retryInput(String id, String key, String reason) throws Exception {
        String body = client.perform(post("/api/test-case-generations/" + id + "/retry").header("Idempotency-Key", key)
                        .contentType("application/json").content("{\"reason\":\"" + reason + "\",\"confirmPossibleCharge\":true}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("data").path("generationId").asText();
    }

    @Test
    void receivingHeadersDoesNotAllowTheBodyToOutliveTheWorkflowDeadlineOrReplayThePost() throws Exception {
        generation.setTimeoutSeconds(1);
        blockResponseBody = true;
        release = new CountDownLatch(1);
        String accepted = client.perform(post("/api/admin/problem-generations").contentType("application/json")
                        .content("{\"topicHint\":\"Sum\",\"testCaseCount\":8,\"targetLanguages\":[\"CPP17\"]}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(accepted).path("data").path("generationId").asText();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
        dispatch.setWorkerEnabled(true);
        assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
        awaitStatus(id, "PROBLEM", "UNCERTAIN");
        assertThat(agentCalls).hasValue(1);
        client.perform(get("/api/admin/problem-generations/" + id))
                .andExpect(jsonPath("$.data.preview").isEmpty())
                .andExpect(jsonPath("$.data.errorMessage").value("MODEL_RESULT_UNCERTAIN"));
    }

    @Test
    void wholeProblemAcceptancePersistsBeforeContactingAnyExecutionDependency() throws Exception {
        String body = """
                {"topicHint":"Integer sum","difficulty":"EASY","targetLanguages":["CPP17"],"testCaseCount":8}
                """;
        var accepted = client.perform(post("/api/admin/problem-generations")
                        .header("Idempotency-Key", "durable-admission").contentType("application/json").content(body))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.status").value("QUEUED"))
                .andReturn().getResponse().getContentAsString();
        String id = json.readTree(accepted).path("data").path("generationId").asText();
        client.perform(get("/api/admin/problem-generations/" + id))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.stage").value("WAITING_DISPATCH"))
                .andExpect(jsonPath("$.data.preview").isEmpty());
        client.perform(post("/api/admin/problem-generations").header("Idempotency-Key", "durable-admission")
                        .contentType("application/json").content(body))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.generationId").value(id));
        assertThat(agentCalls).hasValue(0);
    }

    @Test
    void anAmbiguousAgentResponseIsNotReplayedByMessageRedelivery() throws Exception {
        String accepted = client.perform(post("/api/admin/problem-generations").contentType("application/json")
                        .content("{\"topicHint\":\"Sum\",\"testCaseCount\":8,\"targetLanguages\":[\"CPP17\"]}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(accepted).path("data").path("generationId").asText();
        var message = new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM");
        tasks.receive(message);
        dispatch.setWorkerEnabled(true);
        long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        String state;
        do {
            state = json.readTree(client.perform(get("/api/admin/problem-generations/" + id))
                    .andReturn().getResponse().getContentAsString()).path("data").path("status").asText();
            if (state.equals("UNCERTAIN")) break;
            Thread.sleep(25);
        } while (System.nanoTime() < end);
        assertThat(state).isEqualTo("UNCERTAIN");
        tasks.receive(message);
        tasks.receive(message);
        assertThat(agentCalls).hasValue(1);
        client.perform(get("/api/admin/problem-generations/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.preview").isEmpty())
                .andExpect(jsonPath("$.data.errorMessage").value("MODEL_RESULT_UNCERTAIN"));
    }

    @Test
    void testInputTasksUseTheSameDurableHandoffAndDoNotReplayAnUncertainExtraction() throws Exception {
        String id = acceptInput();
        client.perform(get("/api/test-case-generations/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stage").value("WAITING_DISPATCH"));
        assertThat(agentCalls).hasValue(0);
        var message = new com.example.problem.ai.task.AiTaskMessage(1, id, "INPUT");
        tasks.receive(message);
        dispatch.setWorkerEnabled(true);
        awaitStatus(id, "INPUT", "UNCERTAIN");
        tasks.receive(message);
        assertThat(agentCalls).hasValue(1);
    }

    @Test
    void capacityRejectionsWaitAndStopAfterTheBoundedNumberOfAttempts() throws Exception {
        responseStatus = 429;
        String id = acceptWhole();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
        dispatch.setWorkerEnabled(true);
        awaitStatus(id, "PROBLEM", "FAILED");
        assertThat(agentCalls).hasValue(3);
        client.perform(get("/api/admin/problem-generations/" + id))
                .andExpect(jsonPath("$.data.errorMessage").value("CAPACITY_REJECTED"));
    }

    @Test
    void aLaterCapacityRejectionNeverRestartsAnAlreadyPaidExtraction() throws Exception {
        extractSucceeds = true;
        responseStatus = 429;
        String id = acceptInput();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "INPUT"));
        dispatch.setWorkerEnabled(true);
        awaitStatus(id, "INPUT", "FAILED");
        assertThat(agentCalls).hasValue(2);
        client.perform(get("/api/test-case-generations/" + id))
                .andExpect(jsonPath("$.data.errorMessage").value("CAPACITY_REJECTED"));
    }

    @Test
    void finalDeadlineCheckSeesChangesInsideTheTransactionAndRollsThemBack() throws Exception {
        String id = acceptWhole();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
        var claim = tasks.claim(id);
        assertThat(claim).isNotNull();
        // Bypass the mapper so that a stale session-local query cache would incorrectly allow this write.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tasks.write(claim, () -> {
            db.update("UPDATE oj_ai_task SET deadline_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=?", id);
        })).isInstanceOf(com.example.problem.ai.task.AiTaskBudgetExceededException.class);
        assertThat(tasks.execution(id).remainingMs()).isPositive();
    }

    @Test
    void leaseLossDuringAnAgentCallFencesItsLateResponse() throws Exception {
        release = new CountDownLatch(1);
        String id = acceptWhole();
        var message = new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM");
        tasks.receive(message);
        dispatch.setWorkerEnabled(true);
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        // Inject lease loss at the database boundary; assertions remain at HTTP/model seams.
        db.update("UPDATE oj_ai_task SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=?", id);
        awaitStatus(id, "PROBLEM", "UNCERTAIN");
        release.countDown();
        assertThat(responded.await(5, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(200); // Let the old client consume the completed external response.
        tasks.receive(message);
        client.perform(get("/api/admin/problem-generations/" + id))
                .andExpect(jsonPath("$.data.status").value("UNCERTAIN"))
                .andExpect(jsonPath("$.data.preview").isEmpty());
        assertThat(agentCalls).hasValue(1);
    }

    @Test
    void waitingForTheAgentRenewsIndependentlyAndAnotherRecoveryScanLeavesTheTaskAlone() throws Exception {
        release = new CountDownLatch(1);
        String id = acceptWhole();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
        dispatch.setWorkerEnabled(true);
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(2200); // More than two leases while the HTTP call is still blocked.
        tasks.recoverExpired();
        client.perform(get("/api/admin/problem-generations/" + id))
                .andExpect(jsonPath("$.data.status").value("GENERATING"));
        assertThat(agentCalls).hasValue(1);
        release.countDown();
        awaitStatus(id, "PROBLEM", "UNCERTAIN");
    }

    @Test
    void anInterruptedClaimBeforeAnyModelCallIsSafelyRecovered() throws Exception {
        String id = acceptWhole();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
        tasks.claim(id); // The first process dies immediately after durable claim, before sending HTTP.
        db.update("UPDATE oj_ai_task SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=?", id);
        dispatch.setWorkerEnabled(true);
        awaitStatus(id, "PROBLEM", "UNCERTAIN");
        assertThat(agentCalls).hasValue(1);
    }

    @Test
    void failingToPersistTheOutboxRollsBackAcceptanceAndAllowsTheSameRequestToBeRetried() throws Exception {
        db.execute("CREATE TRIGGER fail_ai_outbox BEFORE INSERT ON oj_ai_task FOR EACH ROW CALL '"
                + FailOutbox.class.getName() + "'");
        String request = "{\"topicHint\":\"Sum\",\"testCaseCount\":8,\"targetLanguages\":[\"CPP17\"]}";
        try {
            client.perform(post("/api/admin/problem-generations").header("Idempotency-Key", "atomic-admission")
                            .contentType("application/json").content(request)).andExpect(status().isInternalServerError());
        } finally { db.execute("DROP TRIGGER fail_ai_outbox"); }
        String body = client.perform(post("/api/admin/problem-generations").header("Idempotency-Key", "atomic-admission")
                        .contentType("application/json").content(request)).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        String id = json.readTree(body).path("data").path("generationId").asText();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
        dispatch.setWorkerEnabled(true);
        awaitStatus(id, "PROBLEM", "UNCERTAIN");
        assertThat(agentCalls).hasValue(1);
    }

    public static class FailOutbox implements org.h2.api.Trigger {
        public void fire(java.sql.Connection connection, Object[] oldRow, Object[] newRow) throws java.sql.SQLException {
            throw new java.sql.SQLException("Injected Outbox persistence failure");
        }
    }

    @ParameterizedTest
    @CsvSource({"INPUT,500", "PROBLEM,500", "INPUT,429", "PROBLEM,429"})
    void errorStatusDeterminesReplaySafetyEvenWhenItsBodyExceedsTheLimit(String kind, int status) throws Exception {
        responseStatus = status;
        errorBody = new byte[1_048_577];
        String id = kind.equals("INPUT") ? acceptInput() : acceptWhole();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, kind));
        dispatch.setWorkerEnabled(true);
        awaitStatus(id, kind, status == 429 ? "FAILED" : "UNCERTAIN");
        String path = kind.equals("INPUT") ? "/api/test-case-generations/" : "/api/admin/problem-generations/";
        client.perform(get(path + id)).andExpect(jsonPath("$.data.errorMessage")
                .value(status == 429 ? "CAPACITY_REJECTED" : "MODEL_RESULT_UNCERTAIN"));
        assertThat(agentCalls).hasValue(status == 429 ? 3 : 1);
    }

    @ParameterizedTest
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "CODINGSTAR_REPLAY_DUPLICATE_PORT", matches = "[0-9]+")
    @CsvSource({"DUPLICATE,DUPLICATE_INPUT", "UNAVAILABLE,PROVIDER_5XX", "TOKEN_COUNT,INVALID_OUTPUT"})
    void realAgentReplayPersistsTeacherDiagnostic(String scenario, String rule) throws Exception {
        if (!scenario.equals("TOKEN_COUNT")) stubEchoSamples();
        int port = Integer.parseInt(System.getenv("CODINGSTAR_REPLAY_" + scenario + "_PORT"));
        String previous = generation.getAgentBaseUrl();
        generation.setAgentBaseUrl("http://127.0.0.1:" + port);
        try {
            String body = client.perform(post("/api/admin/problem-generations").contentType("application/json")
                            .content("""
                                    {"topicHint":"Replay integers","difficulty":"MEDIUM","testCaseCount":8,
                                     "targetLanguages":["CPP17","JAVA21"]}
                                    """))
                    .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
            String id = json.readTree(body).path("data").path("generationId").asText();
            tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
            dispatch.setWorkerEnabled(true);
            if (scenario.equals("DUPLICATE")) {
                awaitStatus(id, "PROBLEM", "DRAFT_REVIEW", 60);
                client.perform(get("/api/admin/problem-generations/" + id))
                        .andExpect(jsonPath("$.data.preview.samples[0].outputData").value("1\n"));
                String frozen = db.queryForObject("SELECT package_json FROM oj_ai_problem_generation WHERE id=?", String.class, id);
                assertThat(json.readTree(frozen).at("/problem/sampleOutput").asText()).isEqualTo("1\n");
                assertThat(json.readTree(frozen).at("/samples/0/outputData").asText()).isEqualTo("1\n");
            }
            if (!scenario.equals("TOKEN_COUNT")) approveFirstDraft(id);
            awaitStatus(id, "PROBLEM", "UNCERTAIN");
            String stage = scenario.equals("TOKEN_COUNT") ? "problem_draft" : "test_plan";
            var response = client.perform(get("/api/admin/problem-generations/" + id))
                    .andExpect(jsonPath("$.data.errorMessage").value("AI:" + stage + ":" + rule))
                    .andExpect(jsonPath("$.data.stages[0].stage").value("problem_draft"))
                    .andExpect(jsonPath("$.data.execution.generationCalls").value(scenario.equals("TOKEN_COUNT") ? 1 : 2));
            if (scenario.equals("TOKEN_COUNT")) {
                response.andExpect(jsonPath("$.data.stages[1].sample").value(2))
                        .andExpect(jsonPath("$.data.stages[1].line").value(2))
                        .andExpect(jsonPath("$.data.stages[1].rule").value("TOKEN_COUNT"));
            }
            if (scenario.equals("UNAVAILABLE")) {
                response.andExpect(jsonPath("$.data.resumeCandidateCount").value(7));
                assertThat(response.andReturn().getResponse().getContentAsString())
                        .doesNotContain("checkpoint", "sourceCode", "inputData", "Echo one integer");
                String stored = db.queryForObject("""
                        SELECT raw_response FROM oj_ai_generation_call WHERE generation_id=? AND stage='RESUME_V1'
                        """, String.class, id);
                assertThat(json.readTree(stored).path("artifacts").size()).isEqualTo(7);
                dispatch.setWorkerEnabled(false);
                String child = null;
                for (int click = 0; click < 2; click++) {
                    var retry = client.perform(post("/api/admin/problem-generations/" + id + "/retry")
                                    .header("Idempotency-Key", "resume-click").contentType("application/json")
                                    .content("{\"reason\":\"Checked outcome\",\"confirmPossibleCharge\":true}"))
                            .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
                    String accepted = json.readTree(retry).path("data").path("generationId").asText();
                    if (child != null) assertThat(accepted).isEqualTo(child);
                    child = accepted;
                }
                var message = new com.example.problem.ai.task.AiTaskMessage(1, child, "PROBLEM");
                tasks.receive(message);
                tasks.receive(message);
                dispatch.setWorkerEnabled(true);
                approveFirstDraft(child);
                awaitStatus(child, "PROBLEM", "UNCERTAIN");
                assertThat(tasks.problemStages(child)).filteredOn(row -> "REUSED".equals(row.status())).hasSize(7);
                assertThat(tasks.problemStages(child)).filteredOn(row -> row.quality() == null && "STARTED".equals(row.status()))
                        .extracting(row -> row.stage()).containsExactly("test_plan");
                client.perform(get("/api/admin/problem-generations/" + child))
                        .andExpect(jsonPath("$.data.execution.generationCalls").value(2))
                        .andExpect(jsonPath("$.data.execution.manualRetries").value(1));
            }
            assertThat(db.queryForObject("SELECT COUNT(*) FROM oj_problem", Integer.class)).isEqualTo(1);
        } finally {
            generation.setAgentBaseUrl(previous);
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "CODINGSTAR_REPLAY_VALID_PORT", matches = "[0-9]+")
    void realAgentReplayReachesTeacherReviewWithPrivateSandbox() throws Exception {
        String previous = generation.getAgentBaseUrl();
        int port = Integer.parseInt(System.getenv("CODINGSTAR_REPLAY_VALID_PORT"));
        generation.setAgentBaseUrl("http://127.0.0.1:" + port);
        try {
            String body = client.perform(post("/api/admin/problem-generations").contentType("application/json")
                            .content("""
                                    {"topicHint":"Echo one integer","difficulty":"MEDIUM","testCaseCount":8,
                                     "targetLanguages":["CPP17","JAVA21"]}
                                    """))
                    .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
            String id = json.readTree(body).path("data").path("generationId").asText();
            tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
            dispatch.setWorkerEnabled(true);
            // Docker must compile and run the validator and full solution matrix.
            approveFirstDraft(id);
            awaitStatus(id, "PROBLEM", "REVIEW_REQUIRED", 480);
            assertThat(tasks.execution(id).generationCalls()).isEqualTo(2);
            assertThat(tasks.problemStages(id)).noneMatch(row -> "review".equals(row.stage()));
            String reviewed = db.queryForObject("SELECT package_json FROM oj_ai_problem_generation WHERE id=?", String.class, id);
            assertThat(json.readTree(reviewed).at("/review/differentialPassed").asBoolean()).isTrue();
            assertThat(json.readTree(reviewed).path("review").has("approved")).isFalse();
            assertThat(db.queryForObject("SELECT publication_status FROM oj_problem WHERE id=(SELECT problem_id FROM oj_ai_problem_generation WHERE id=?)",
                    String.class, id)).isEqualTo("DRAFT");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM oj_test_case WHERE sample=0", Integer.class)).isEqualTo(8);
        } finally {
            generation.setAgentBaseUrl(previous);
        }
    }

    @Test
    void numberedProblemsAreAllocatedOnCreateAndImmutableOnEdit() throws Exception {
        var payload = (tools.jackson.databind.node.ObjectNode) json.readTree("""
                {"title":"Numbered","description":"Echo","inputDescription":"Integer","outputDescription":"Integer",
                 "sampleInput":"1","sampleOutput":"1","timeLimitMs":1000,"memoryLimitMb":128,"supportedLanguages":["CPP17"]}
                """);
        String endpoint = "/api/admin/problems";
        String response = client.perform(post(endpoint).contentType("application/json").content(payload.toString()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String key = json.readTree(response).path("data").path("id").asText();
        assertThat(key).matches("P[0-9]{5}");
        payload.put("title", "Updated title");
        client.perform(put(endpoint + "/" + key).contentType("application/json").content(payload.toString()))
                .andExpect(jsonPath("$.data.id").value(key));
        payload.put("problemKey", "P99999");
        client.perform(put(endpoint + "/" + key).contentType("application/json").content(payload.toString()))
                .andExpect(status().isBadRequest());
        client.perform(post(endpoint).contentType("application/json").content(payload.toString()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void teacherCanReloadOnlySafeStageFactsAfterAnInvalidDraft() throws Exception {
        responseStatus = 502;
        errorBody = """
                {"diagnostic":{"stage":"problem_draft","rule":"INVALID_OUTPUT"},"_meta":{"stages":[
                  {"eventIndex":1,"stage":"problem_draft","status":"FAILED","startedMs":1797000000000,"durationMs":40,
                   "sample":2,"line":2,"expectedTokens":5,"actualTokens":1,"rule":"TOKEN_COUNT","source":"PRIVATE"},
                  {"eventIndex":2,"stage":"problem_draft","status":"COMPLETED","startedMs":1797000000040,"durationMs":31},
                  {"eventIndex":2,"stage":"problem_draft","status":"COMPLETED","startedMs":1797000000040,"durationMs":31},
                  {"eventIndex":3,"stage":"test_plan","status":"FAILED","startedMs":1797000000071,"durationMs":20,
                   "sample":1,"line":3,"rule":"PRIVATE","inputData":"PRIVATE"}
                ]}}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String id = acceptWhole();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
        dispatch.setWorkerEnabled(true);
        awaitStatus(id, "PROBLEM", "UNCERTAIN");
        for (int i = 0; i < 2; i++) {
            var body = client.perform(get("/api/admin/problem-generations/" + id))
                    .andExpect(jsonPath("$.data.stages.length()").value(3))
                    .andExpect(jsonPath("$.data.stages[0].sample").value(2))
                    .andExpect(jsonPath("$.data.stages[0].expectedTokens").value(5))
                    .andExpect(jsonPath("$.data.stages[1].status").value("COMPLETED"))
                    .andExpect(jsonPath("$.data.stages[2].sequence").value(3))
                    .andExpect(jsonPath("$.data.stages[2].line").doesNotExist())
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain("PRIVATE");
        }
        AuthContext.bind(new CurrentUser(12L, "other", "Other", UserRole.TEACHER));
        client.perform(get("/api/admin/problem-generations/" + id)).andExpect(status().isNotFound());
        AuthContext.bind(new CurrentUser(11L, "student", "Student", UserRole.STUDENT));
        client.perform(get("/api/admin/problem-generations/" + id)).andExpect(status().isForbidden());
        AuthContext.clear();
        client.perform(get("/api/admin/problem-generations/" + id)).andExpect(status().isUnauthorized());
    }

    @Test
    void stageIsDurableBeforePaidPostReturnsAndFinalSnapshotAppendsOnlyTheTail() throws Exception {
        release = new CountDownLatch(1);
        String start = """
                {"eventIndex":1,"stage":"problem_draft","status":"STARTED","startedMs":1797000000000,"durationMs":0}
                """;
        liveBody = ("{\"stages\":[" + start + "]}").getBytes();
        errorBody = ("""
                {"diagnostic":{"stage":"problem_draft","rule":"INVALID_OUTPUT"},"_meta":{"stages":[%s,
                {"eventIndex":2,"stage":"problem_draft","status":"FAILED","startedMs":1797000000000,"durationMs":3000}]}}
                """.formatted(start)).getBytes();
        String id = acceptWhole();
        tasks.receive(new com.example.problem.ai.task.AiTaskMessage(1, id, "PROBLEM"));
        dispatch.setWorkerEnabled(true);
        try {
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 50 && tasks.problemStages(id).isEmpty(); i++) Thread.sleep(100);
            client.perform(get("/api/admin/problem-generations/" + id))
                    .andExpect(jsonPath("$.data.status").value("GENERATING"))
                    .andExpect(jsonPath("$.data.stages[0].status").value("STARTED"));
        } finally { release.countDown(); }
        awaitStatus(id, "PROBLEM", "UNCERTAIN");
        assertThat(tasks.problemStages(id)).extracting(row -> row.status()).containsExactly("STARTED", "FAILED");
        assertThat(agentCalls).hasValue(1);
    }

    private String acceptWhole() throws Exception {
        String body = client.perform(post("/api/admin/problem-generations").contentType("application/json")
                        .content("{\"topicHint\":\"Sum\",\"testCaseCount\":8,\"targetLanguages\":[\"CPP17\"]}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("data").path("generationId").asText();
    }

    @Test
    void countAloneCreatesAReplayableTaskWithAutomaticCoverage() throws Exception {
        var url = "/api/problems/ai-fixture/test-case-generations";
        String body = client.perform(post(url).header("Idempotency-Key", "automatic-coverage")
                        .contentType("application/json").content("{\"caseCount\":3}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(body).path("data").path("generationId").asText();
        assertThat(db.queryForObject("SELECT strategy FROM oj_ai_test_generation WHERE id=?", String.class, id))
                .isEqualTo("BALANCED");
        assertThat(db.queryForObject("SELECT categories FROM oj_ai_test_generation WHERE id=?", String.class, id))
                .contains("BOUNDARY", "ADVERSARIAL");
        String replay = client.perform(post(url).header("Idempotency-Key", "automatic-coverage")
                        .contentType("application/json").content("{\"caseCount\":3}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(replay).path("data").path("generationId").asText()).isEqualTo(id);
    }

    private String acceptInput() throws Exception {
        String body = client.perform(post("/api/problems/ai-fixture/test-case-generations").contentType("application/json")
                        .content("{\"caseCount\":1,\"strategy\":\"BALANCED\",\"categories\":[\"NORMAL\"],\"avoidExistingCases\":false}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("data").path("generationId").asText();
    }

    private void awaitStatus(String id, String kind, String expected) throws Exception {
        awaitStatus(id, kind, expected, 10);
    }

    private void awaitStatus(String id, String kind, String expected, int seconds) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        String url = kind.equals("INPUT") ? "/api/test-case-generations/" : "/api/admin/problem-generations/";
        String state;
        do {
            state = json.readTree(client.perform(get(url + id)).andReturn().getResponse().getContentAsString())
                    .path("data").path("status").asText();
            if (state.equals(expected) || state.equals("FAILED") || state.equals("UNCERTAIN")) break;
            Thread.sleep(seconds > 10 ? 500 : 25);
        } while (System.nanoTime() < end);
        assertThat(state).isEqualTo(expected);
    }
}
