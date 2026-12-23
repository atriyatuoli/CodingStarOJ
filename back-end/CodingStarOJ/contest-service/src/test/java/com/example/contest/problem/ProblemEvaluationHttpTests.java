package com.example.contest.problem;

import com.example.problem.domain.LocalProblemCatalogDirectory;
import com.example.problem.domain.LocalProblemEvaluationDirectory;
import com.example.problem.domain.ProblemCatalogController;
import com.example.problem.domain.ProblemEvaluationController;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.properties.JudgeProperties;
import com.example.common.web.config.BrowserSecurityConfig;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemEvaluationEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemEvaluationMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.mapper.TestCaseMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.beans.BeanUtils;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = ProblemEvaluationHttpTests.Application.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "management.endpoint.health.group.readiness.include=readinessState",
        "service.internal.caller-tokens.oj-core=fixture-core-token",
        "service.internal.caller-tokens.oj-contest=fixture-contest-token",
        "service.internal.caller-tokens.oj-submission=fixture-submission-token"})
@AutoConfigureMockMvc
class ProblemEvaluationHttpTests {
    @Autowired private MockMvc client;
    @Autowired private ProblemMapper problems;
    @Autowired private ProblemSolutionMapper solutions;
    @Autowired private TestCaseMapper cases;
    @Autowired private ProblemEvaluationMapper evaluations;
    @Autowired private ObjectMapper mapper;
    @Autowired private com.example.problem.service.ProblemService problemService;
    @Autowired private com.example.problem.service.ProblemMetadataService metadata;
    @Autowired private com.example.problem.service.ProblemPersonalStateService personal;

    @BeforeEach
    void setUp() {
        reset(problems, solutions, cases, evaluations, problemService, metadata, personal);
        for (Class<?> type : new Class<?>[]{ProblemEntity.class, ProblemSolutionEntity.class, TestCaseEntity.class}) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), type);
        }
        Map<String, ProblemEvaluationEntity> stored = new HashMap<>();
        when(evaluations.selectById(anyString())).thenAnswer(invocation -> stored.get(invocation.getArgument(0)));
        when(evaluations.insert(any(ProblemEvaluationEntity.class))).thenAnswer(invocation -> {
            ProblemEvaluationEntity row = invocation.getArgument(0);
            ProblemEvaluationEntity persisted = new ProblemEvaluationEntity();
            BeanUtils.copyProperties(row, persisted);
            // MySQL DATETIME stores seconds, unlike the in-memory LocalDateTime value.
            persisted.setCreatedAt(row.getCreatedAt().withNano(0));
            stored.put(row.getEvaluationVersion(), persisted);
            return 1;
        });
    }

    @Test
    void contestCallerCannotUpgradeCatalogAccessToHiddenEvaluationData() throws Exception {
        client.perform(get("/internal/v1/problems/evaluations/" + "f".repeat(64))
                        .header("X-Internal-Caller", "oj-contest").header("X-Internal-Token", "fixture-contest-token"))
                .andExpect(status().isForbidden());
    }

    @Test
    void contestPageContainsOnlyStatementSamplesAndTheForwardedViewersPersonalState() throws Exception {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setPublicationStatus("PUBLISHED");
        problem.setSupportedLanguages("CPP17");
        when(problems.selectOne(any())).thenReturn(problem);
        when(solutions.selectCount(any())).thenReturn(1L);
        var cached = new com.example.pojo.vo.ProblemDetailVO();
        cached.setId("a-plus-b");
        cached.setLanguageLimits(Map.of(com.example.pojo.enums.Language.PYTHON3,
                new com.example.pojo.vo.ExecutionLimits(2000, 512)));
        cached.setDescription("Statement");
        cached.setSampleInput("1 2");
        cached.setSampleOutput("3");
        when(problemService.getProblemDetail("a-plus-b")).thenReturn(cached);
        when(metadata.getMetadata("a-plus-b")).thenReturn(new com.example.pojo.vo.ProblemMetadataVO());
        when(personal.statusForViewer(any(), any())).thenAnswer(invocation -> {
            var state = new com.example.pojo.vo.ProblemPersonalStatusVO();
            state.setPersonalStateAvailable(true);
            state.setFavorite(Long.valueOf(10).equals(invocation.getArgument(1)));
            state.setSolved(false);
            return state;
        });
        String path = "/internal/v1/problem-catalog/a-plus-b/page";
        String body = client.perform(post(path)
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType("application/json").content("{\"userId\":10,\"teacher\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.favorite").value(true))
                .andExpect(jsonPath("$.data.languageLimits.PYTHON3.timeLimitMs").value(2000))
                .andExpect(jsonPath("$.data.sampleOutput").value("3"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("expectedOutput", "sourceCode", "hiddenCases", "referenceSolutions");
        client.perform(post(path)
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType("application/json").content("{\"userId\":20,\"teacher\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.favorite").value(false));
        assertThat(cached.getFavorite()).isNull();
        client.perform(post(path)
                        .header("X-Internal-Caller", "oj-submission").header("X-Internal-Token", "fixture-submission-token")
                        .contentType("application/json").content("{\"userId\":10,\"teacher\":true}"))
                .andExpect(status().isForbidden());
        problem.setArchived(true);
        client.perform(post(path)
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType("application/json").content("{\"userId\":10,\"teacher\":false}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void boundedCatalogReturnsOnlyRequestedNamesAndRejectsBrowserIdentityHeaders() throws Exception {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setTitle("Sum");
        problem.setDescription("private-statement");
        when(problems.selectByIds(any())).thenReturn(List.of(problem));
        String body = client.perform(post("/internal/v1/problem-catalog/summaries")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType("application/json").content("{\"problemIds\":[7]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].problemKey").value("a-plus-b"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("description", "private-statement", "sourceCode", "inputData", "expectedOutput");
        client.perform(post("/internal/v1/problem-catalog/summaries")
                        .header("X-User-Role", "TEACHER")
                        .contentType("application/json").content("{\"problemIds\":[7]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void contestReadinessIncludesHiddenCaseGateWithoutDisclosingTheTestSet() throws Exception {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setPublicationStatus("PUBLISHED");
        problem.setSupportedLanguages("CPP17");
        when(problems.selectOne(any())).thenReturn(problem);
        when(solutions.selectCount(any())).thenReturn(1L);
        when(cases.selectCount(any())).thenReturn(2L);

        String body = client.perform(get("/internal/v1/problems/a-plus-b/readiness")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.facts.problemId").value(7))
                .andExpect(jsonPath("$.data.facts.referenceSolutionReady").value(true))
                .andExpect(jsonPath("$.data.hiddenCasesReady").value(true))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("expectedOutput", "inputData", "sourceCode", "caseCount");
    }

    @Test
    void authenticatedFactsExposeReadinessWithoutHiddenTestsOrReferenceSource() throws Exception {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setPublicationStatus("PUBLISHED");
        problem.setSupportedLanguages("CPP17,JAVA21");
        problem.setArchived(false);
        problem.setDescription("private-statement");
        when(problems.selectOne(any())).thenReturn(problem);
        when(solutions.selectCount(any())).thenReturn(1L);

        String body = client.perform(get("/internal/v1/problems/a-plus-b/facts")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.problemId").value(7))
                .andExpect(jsonPath("$.data.problemKey").value("a-plus-b"))
                .andExpect(jsonPath("$.data.referenceSolutionReady").value(true))
                .andExpect(jsonPath("$.data.supportedLanguages[1]").value("JAVA21"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("inputData", "expectedOutput", "sourceCode", "private-statement");
    }

    @Test
    void capturesTheControlledTestSetLimitsAndComparisonPolicy() throws Exception {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setPublicationStatus("PUBLISHED");
        problem.setSupportedLanguages("CPP17,JAVA21,PYTHON3");
        problem.setTimeLimitMs(1000L);
        problem.setMemoryLimitMb(256L);
        when(problems.lockByKey(any())).thenReturn(problem);
        TestCaseEntity hidden = new TestCaseEntity();
        hidden.setCaseIndex(2);
        hidden.setInputData("1 2\n");
        hidden.setExpectedOutput("3\n");
        hidden.setSample(false);
        when(cases.lockEvaluationCases(problem.getId())).thenReturn(List.of(hidden));

        client.perform(post("/internal/v1/problems/a-plus-b/evaluations")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.evaluationVersion").isString())
                .andExpect(jsonPath("$.data.data.timeLimitMs").value(1000))
                .andExpect(jsonPath("$.data.data.memoryLimitMb").value(256))
                .andExpect(jsonPath("$.data.data.languageLimits.PYTHON3.timeLimitMs").value(2000))
                .andExpect(jsonPath("$.data.data.languageLimits.PYTHON3.memoryLimitMb").value(512))
                .andExpect(jsonPath("$.data.data.languageLimits.CPP17.timeLimitMs").value(1000))
                .andExpect(jsonPath("$.data.data.comparisonPolicy").value("lines-trailing-whitespace-v1"))
                .andExpect(jsonPath("$.data.data.cases[0].expectedOutput").value("3\n"));
    }

    @Test
    void aBoundVersionKeepsItsTestDataAfterTheProblemChanges() throws Exception {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setPublicationStatus("PUBLISHED");
        problem.setSupportedLanguages("CPP17");
        problem.setTimeLimitMs(1000L);
        problem.setMemoryLimitMb(256L);
        when(problems.lockByKey(any())).thenReturn(problem);
        TestCaseEntity testCase = new TestCaseEntity();
        testCase.setCaseIndex(1);
        testCase.setInputData("1 2\n");
        testCase.setExpectedOutput("3\n");
        testCase.setSample(true);
        when(cases.lockEvaluationCases(problem.getId())).thenReturn(List.of(testCase));
        var originalResponse = capture();
        assertThat(originalResponse.path("data").path("schemaVersion").asInt()).isEqualTo(1);
        assertThat(originalResponse.path("data").has("languageLimits")).isFalse();
        String original = originalResponse.path("evaluationVersion").asString();
        assertThat(capture()).isEqualTo(originalResponse);

        problem.setTimeLimitMs(2000L);
        problem.setMemoryLimitMb(512L);
        testCase.setInputData("10 20\n");
        testCase.setExpectedOutput("30\n");
        assertThat(capture().path("evaluationVersion").asString()).isNotEqualTo(original);

        client.perform(get("/internal/v1/problems/evaluations/" + original)
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.evaluationVersion").value(original))
                .andExpect(jsonPath("$.data.data.timeLimitMs").value(1000))
                .andExpect(jsonPath("$.data.data.memoryLimitMb").value(256))
                .andExpect(jsonPath("$.data.data.cases[0].inputData").value("1 2\n"))
                .andExpect(jsonPath("$.data.data.cases[0].expectedOutput").value("3\n"));
    }

    private tools.jackson.databind.JsonNode capture() throws Exception {
        String body = client.perform(post("/internal/v1/problems/a-plus-b/evaluations")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).path("data");
    }

    @Test
    void browserCookiesAndRoleHeadersCannotReadOrCaptureHiddenEvaluationData() throws Exception {
        client.perform(get("/internal/v1/problems/a-plus-b/facts")
                        .cookie(new jakarta.servlet.http.Cookie("JSESSIONID", "browser-session"))
                        .header("X-User-Role", "TEACHER"))
                .andExpect(status().isUnauthorized());
        client.perform(post("/internal/v1/problems/a-plus-b/evaluations")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "wrong-token"))
                .andExpect(status().isUnauthorized());
        client.perform(get("/internal/v1/problems/evaluations/" + "f".repeat(64)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unknownAndMalformedVersionsHaveExplicitErrors() throws Exception {
        client.perform(get("/internal/v1/problems/evaluations/" + "f".repeat(64))
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("EVALUATION_NOT_FOUND"));
        client.perform(get("/internal/v1/problems/evaluations/not-a-version")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void corruptedStoredDataFailsClosedWithoutExposingItsContents() throws Exception {
        ProblemEvaluationEntity corrupted = new ProblemEvaluationEntity();
        corrupted.setEvaluationVersion("f".repeat(64));
        corrupted.setProblemId(7L);
        corrupted.setDataJson("private-corrupt-evaluation-payload");
        when(evaluations.selectById("f".repeat(64))).thenReturn(corrupted);

        String body = client.perform(get("/internal/v1/problems/evaluations/" + "f".repeat(64))
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("EVALUATION_DATA_UNAVAILABLE"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("private-corrupt-evaluation-payload");
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @ConfigurationPropertiesScan("com.example.common.properties")
    @ComponentScan("com.example.common.web.internal")
    @Import({JudgeProperties.class, BrowserSecurityConfig.class, GlobalExceptionHandler.class,
            LocalProblemEvaluationDirectory.class,LocalProblemCatalogDirectory.class,
            ProblemEvaluationController.class,ProblemCatalogController.class})
    static class Application {
        @Bean ProblemMapper problemMapper() { return mock(ProblemMapper.class); }
        @Bean ProblemSolutionMapper solutionMapper() { return mock(ProblemSolutionMapper.class); }
        @Bean TestCaseMapper testCaseMapper() { return mock(TestCaseMapper.class); }
        @Bean ProblemEvaluationMapper evaluationMapper() { return mock(ProblemEvaluationMapper.class); }
        @Bean com.example.problem.service.ProblemService problemService() { return mock(com.example.problem.service.ProblemService.class); }
        @Bean com.example.problem.service.ProblemMetadataService metadataService() { return mock(com.example.problem.service.ProblemMetadataService.class); }
        @Bean com.example.problem.service.ProblemPersonalStateService personalStateService() { return mock(com.example.problem.service.ProblemPersonalStateService.class); }
    }
}
