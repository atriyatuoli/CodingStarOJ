package com.example.problem.service.impl;

import com.example.problem.service.impl.AiTestGenerationServiceImpl;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.aigen.InputSpec;
import com.example.common.exception.BusinessException;
import com.example.common.judge.TestCaseInputNormalizer;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.dto.CreateAiTestGenerationDTO;
import com.example.pojo.entity.AiGenerationCallEntity;
import com.example.pojo.entity.AiTestGenerationEntity;
import com.example.pojo.entity.AiTestInputCandidateEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.AiCandidateValidationStatus;
import com.example.pojo.enums.AiGenerationStatus;
import com.example.pojo.enums.UserRole;
import com.example.problem.ai.AiTestCaseAgentClient;
import com.example.common.web.auth.CurrentUser;
import com.example.problem.mapper.AiGenerationCallMapper;
import com.example.problem.mapper.AiTestGenerationMapper;
import com.example.problem.mapper.AiTestInputCandidateMapper;
import com.example.problem.service.DiscriminationScoringService;
import com.example.problem.service.ProblemService;
import com.example.problem.service.ReferenceSolutionService;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiTestGenerationServiceImplTests {
    @Mock
    private AiTestGenerationMapper generationMapper;
    @Mock
    private AiTestInputCandidateMapper candidateMapper;
    @Mock
    private AiGenerationCallMapper callMapper;
    @Mock
    private ProblemService problemService;
    @Mock
    private CurrentUserAccess userService;
    @Mock
    private AiTestCaseAgentClient agentClient;
    @Mock
    private ReferenceSolutionService referenceSolutionService;
    @Mock
    private DiscriminationScoringService discriminationScoringService;
    @Mock
    private ExecutorService executor;

    @Mock private com.example.problem.ai.task.AiTaskStore tasks;

    private final ObjectMapper objectMapper = JsonMapper.builderWithJackson2Defaults().build();
    private AiTestGenerationServiceImpl service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), AiGenerationCallEntity.class);
        AiGenerationProperties properties = new AiGenerationProperties();
        properties.setScoringEnabled(false);
        service = new AiTestGenerationServiceImpl(
                generationMapper,
                candidateMapper,
                callMapper,
                problemService,
                userService,
                agentClient,
                properties,
                referenceSolutionService,
                discriminationScoringService,
                objectMapper,
                tasks, org.mockito.Mockito.mock(com.example.problem.domain.change.ProblemEvaluationChanges.class)
        );
    }

    @BeforeEach
    void runExistingDeterministicFixturesInsideTheClaimBoundary() {
        org.mockito.Mockito.lenient().doAnswer(call -> ((java.util.function.Supplier<?>) call.getArgument(1)).get())
                .when(tasks).write(any(), any(java.util.function.Supplier.class));
        org.mockito.Mockito.lenient().doAnswer(call -> { ((Runnable) call.getArgument(1)).run(); return null; })
                .when(tasks).write(any(), any(Runnable.class));
        org.mockito.Mockito.lenient().doAnswer(call -> ((java.util.function.Supplier<?>) call.getArgument(2)).get())
                .when(tasks).model(any(), anyString(), any(java.util.function.Supplier.class));
        org.mockito.Mockito.lenient().doAnswer(call -> { ((Runnable) call.getArgument(1)).run(); return null; })
                .when(tasks).finish(any(), any(Runnable.class));
    }

    @Test
    void callsWorkflowOnceWithAllCategoriesAndAcceptsAReviewedPartialBatch() throws Exception {
        ProblemEntity problem = problem("1\n");
        InputSpec spec = oneIntegerSpec(0, 100);
        AiTestGenerationEntity generation = generation(problem, spec, 3);
        CreateAiTestGenerationDTO request = request(
                3,
                List.of("NORMAL", "BOUNDARY", "ADVERSARIAL"),
                false
        );
        stubTask(generation, problem);
        when(agentClient.generateCall(
                eq(problem),
                any(CreateAiTestGenerationDTO.class),
                eq(spec),
                any(AiTestCaseAgentClient.ExistingSummary.class)
        )).thenReturn(agentCall(List.of(
                candidate("NORMAL", "2\n"),
                candidate("BOUNDARY", "100\n")
        )));
        stubReadyOutputs(problem);

        service.execute(new com.example.problem.ai.task.AiTaskClaim(generation.getId(), "INPUT", "fixture", 1L, 1), request);

        ArgumentCaptor<CreateAiTestGenerationDTO> requestCaptor =
                ArgumentCaptor.forClass(CreateAiTestGenerationDTO.class);
        verify(agentClient, times(1)).generateCall(
                eq(problem),
                requestCaptor.capture(),
                eq(spec),
                any(AiTestCaseAgentClient.ExistingSummary.class)
        );
        verify(agentClient, never()).generateCall(
                any(ProblemEntity.class),
                any(CreateAiTestGenerationDTO.class),
                any(InputSpec.class)
        );
        assertThat(requestCaptor.getValue().getCaseCount()).isEqualTo(3);
        assertThat(requestCaptor.getValue().getCategories())
                .containsExactly("NORMAL", "BOUNDARY", "ADVERSARIAL");
        assertThat(generation.getGeneratedCount()).isEqualTo(2);
        assertThat(generation.getValidCount()).isEqualTo(2);
        assertThat(generation.getStatus()).isEqualTo(AiGenerationStatus.PARTIAL_SUCCESS.name());
        verify(callMapper).insert(any(AiGenerationCallEntity.class));
    }

    @Test
    void exposesKnowledgeReferencesFromStoredAuditAndToleratesLegacyOrTruncatedAudit() throws Exception {
        AiTestGenerationEntity generation = generation(problem("1\n"), oneIntegerSpec(0, 100), 1);
        generation.setUserId(11L);
        generation.setGeneratedCount(1);
        when(generationMapper.selectById(generation.getId())).thenReturn(generation);
        when(userService.requireCurrentUser()).thenReturn(new CurrentUser(11L, "teacher", "Teacher", UserRole.TEACHER));
        when(candidateMapper.selectList(any())).thenReturn(List.of());
        AiGenerationCallEntity call = new AiGenerationCallEntity();
        when(callMapper.latestGenerationResponse(generation.getId())).thenAnswer(ignored -> call.getRawResponse());
        call.setRawResponse("""
                {"retrieval":{"version":"milvus-bm25-v1","mode":"BM25","status":"HIT", "durationMs":1,
                "contextChars":100,"sources":[{"id":"kt_111111111111111111111111","title":"Integer boundaries",
                "source":"numbers.md","revision":"aaaaaaaaaaaaaaaa","score":5.0}]}}
                """);

        var response = service.get(generation.getId());
        assertThat(response.getKnowledgeRetrieval().status()).isEqualTo("HIT");
        assertThat(response.getKnowledgeRetrieval().sources()).singleElement()
                .extracting(source -> source.source()).isEqualTo("numbers.md");

        generation.setGeneratedCount(0);
        generation.setStatus(AiGenerationStatus.FAILED.name());
        assertThat(service.get(generation.getId()).getKnowledgeRetrieval().status()).isEqualTo("HIT");

        call.setRawResponse("{}");
        assertThat(service.get(generation.getId()).getKnowledgeRetrieval()).isNull();
        call.setRawResponse("{\"retrieval\":");
        assertThat(service.get(generation.getId()).getKnowledgeRetrieval()).isNull();
    }

    @Test
    void keepsTaskPartialWhenPythonWorkflowWasPartialDespiteReturningEnoughCandidates() throws Exception {
        ProblemEntity problem = problem("1\n");
        InputSpec spec = oneIntegerSpec(0, 100);
        AiTestGenerationEntity generation = generation(problem, spec, 1);
        CreateAiTestGenerationDTO request = request(1, List.of("NORMAL"), false);
        stubTask(generation, problem);
        when(agentClient.generateCall(
                eq(problem), eq(request), eq(spec), any(AiTestCaseAgentClient.ExistingSummary.class)
        )).thenReturn(new AiTestCaseAgentClient.AgentCall<>(
                List.of(candidate("NORMAL", "2\n")),
                "workflow audit",
                "workflow response audit",
                10,
                20,
                30L,
                "PARTIAL"
        ));
        stubReadyOutputs(problem);

        service.execute(new com.example.problem.ai.task.AiTaskClaim(generation.getId(), "INPUT", "fixture", 1L, 1), request);

        assertThat(generation.getGeneratedCount()).isEqualTo(1);
        assertThat(generation.getValidCount()).isEqualTo(1);
        assertThat(generation.getStatus()).isEqualTo(AiGenerationStatus.PARTIAL_SUCCESS.name());
        assertThat(generation.getWarnings()).contains("reviewer-approved partial results");
    }

    @Test
    void rejectsNullOrBlankCategoriesBeforeCreatingTask() {
        CreateAiTestGenerationDTO nullCategory = request(
                1,
                Arrays.asList("NORMAL", null),
                true
        );
        CreateAiTestGenerationDTO blankCategory = request(1, List.of(" "), true);

        assertThatThrownBy(() -> service.create("workflow-problem", nullCategory, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("categories");
        assertThatThrownBy(() -> service.create("workflow-problem", blankCategory, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("categories");
        verifyNoInteractions(problemService, userService, executor);
    }

    @Test
    void sendsOnlyCanonicalHashesForHiddenInputs() throws Exception {
        ProblemEntity problem = problem("sample\r\n");
        InputSpec spec = oneStringSpec();
        AiTestGenerationEntity generation = generation(problem, spec, 1);
        CreateAiTestGenerationDTO request = request(1, List.of("NORMAL"), true);
        TestCaseEntity hidden = new TestCaseEntity();
        hidden.setInputData("hidden  value\r\n\r\n");
        stubTask(generation, problem);
        when(problemService.listTestCases(problem.getId())).thenReturn(List.of(hidden));
        when(agentClient.generateCall(
                eq(problem),
                eq(request),
                eq(spec),
                any(AiTestCaseAgentClient.ExistingSummary.class)
        )).thenReturn(agentCall(List.of(candidate("NORMAL", "fresh\n"))));
        stubReadyOutputs(problem);

        service.execute(new com.example.problem.ai.task.AiTaskClaim(generation.getId(), "INPUT", "fixture", 1L, 1), request);

        ArgumentCaptor<AiTestCaseAgentClient.ExistingSummary> summaryCaptor =
                ArgumentCaptor.forClass(AiTestCaseAgentClient.ExistingSummary.class);
        verify(agentClient).generateCall(eq(problem), eq(request), eq(spec), summaryCaptor.capture());
        JsonNode summary = objectMapper.valueToTree(summaryCaptor.getValue());
        assertThat(summary.path("existingCount").asInt()).isEqualTo(2);
        assertThat(summary.path("inputHashes").isArray()).isTrue();
        assertThat(summary.path("inputHashes"))
                .extracting(JsonNode::asText)
                .containsExactlyInAnyOrder(
                        canonicalHash(problem.getSampleInput()),
                        canonicalHash(hidden.getInputData())
                );
        assertThat(summary.path("categoryCounts").size()).isZero();
        assertThat(summary.toString()).doesNotContain("hidden", "sample", "value");
        for (JsonNode hash : summary.path("inputHashes")) {
            assertThat(hash.asText()).matches("[0-9a-f]{64}");
        }
    }

    @Test
    void preservesInternalWhitespaceInCandidateExecutionText() throws Exception {
        ProblemEntity problem = problem("sample data\n");
        InputSpec spec = new InputSpec(
                List.of(
                        new InputSpec.LineRule("1", List.of(stringToken(), stringToken())),
                        new InputSpec.LineRule("1", List.of(stringToken(), stringToken()))
                ),
                4,
                256,
                List.of()
        );
        AiTestGenerationEntity generation = generation(problem, spec, 1);
        CreateAiTestGenerationDTO request = request(1, List.of("NORMAL"), false);
        String generatedInput = "left  right\r\n  keep\tgap  \r\n";
        String executionInput = "left  right\n  keep\tgap  \n";
        stubTask(generation, problem);
        when(agentClient.generateCall(
                eq(problem), eq(request), eq(spec), any(AiTestCaseAgentClient.ExistingSummary.class)
        )).thenReturn(agentCall(List.of(candidate("NORMAL", generatedInput))));
        stubReadyOutputs(problem);

        service.execute(new com.example.problem.ai.task.AiTaskClaim(generation.getId(), "INPUT", "fixture", 1L, 1), request);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<AiTestInputCandidateEntity>> candidatesCaptor =
                ArgumentCaptor.forClass(List.class);
        verify(referenceSolutionService).deriveExpectedOutputs(eq(problem), candidatesCaptor.capture());
        assertThat(candidatesCaptor.getValue()).singleElement().satisfies(candidate ->
                assertThat(candidate.getInputData()).isEqualTo(executionInput)
        );
    }

    @Test
    void blocksInputSpecViolationsBeforeReferenceExecution() throws Exception {
        ProblemEntity problem = problem("1\n");
        InputSpec spec = oneIntegerSpec(0, 10);
        AiTestGenerationEntity generation = generation(problem, spec, 1);
        CreateAiTestGenerationDTO request = request(1, List.of("BOUNDARY"), false);
        stubTask(generation, problem);
        when(agentClient.generateCall(
                eq(problem), eq(request), eq(spec), any(AiTestCaseAgentClient.ExistingSummary.class)
        )).thenReturn(agentCall(List.of(candidate("BOUNDARY", "99\n"))));

        service.execute(new com.example.problem.ai.task.AiTaskClaim(generation.getId(), "INPUT", "fixture", 1L, 1), request);

        ArgumentCaptor<AiTestInputCandidateEntity> candidateCaptor =
                ArgumentCaptor.forClass(AiTestInputCandidateEntity.class);
        verify(candidateMapper).insert(candidateCaptor.capture());
        assertThat(candidateCaptor.getValue().getValidationStatus())
                .isEqualTo(AiCandidateValidationStatus.SPEC_VIOLATION.name());
        assertThat(candidateCaptor.getValue().getValidationDetail())
                .contains("\"passed\":false")
                .doesNotContain("advisory");
        verify(referenceSolutionService, never()).deriveExpectedOutputs(any(), anyList());
        assertThat(generation.getStatus()).isEqualTo(AiGenerationStatus.FAILED.name());
    }

    @Test
    void failsBeforeAgentCallWhenProblemChangedWhileQueued() throws Exception {
        ProblemEntity original = problem("1\n");
        InputSpec spec = oneIntegerSpec(0, 10);
        AiTestGenerationEntity generation = generation(original, spec, 1);
        ProblemEntity changed = problem("2\n");
        changed.setDescription("changed while queued");
        CreateAiTestGenerationDTO request = request(1, List.of("NORMAL"), false);
        when(generationMapper.selectById(generation.getId())).thenReturn(generation);
        when(problemService.getProblemEntity(generation.getProblemKey())).thenReturn(changed);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.execute(
                new com.example.problem.ai.task.AiTaskClaim(generation.getId(), "INPUT", "fixture", 1L, 1), request))
                .isInstanceOf(com.example.common.exception.BusinessException.class)
                .hasMessage("Problem content changed after this generation task was created");

        assertThat(generation.getStartedAt()).isNull();
        verifyNoInteractions(agentClient, referenceSolutionService, candidateMapper, callMapper);
    }

    @Test
    void acceptsEmptyInputAsTheOnlyNoStdinCandidateAndOmitsEmptySampleFromSummary() throws Exception {
        ProblemEntity problem = problem("");
        InputSpec spec = new InputSpec(List.of(), 0, 0, List.of());
        AiTestGenerationEntity generation = generation(problem, spec, 1);
        CreateAiTestGenerationDTO request = request(1, List.of("NORMAL"), false);
        stubTask(generation, problem);
        when(agentClient.generateCall(
                eq(problem), eq(request), eq(spec), any(AiTestCaseAgentClient.ExistingSummary.class)
        )).thenReturn(agentCall(List.of(candidate("NORMAL", ""))));
        stubReadyOutputs(problem);

        service.execute(new com.example.problem.ai.task.AiTaskClaim(generation.getId(), "INPUT", "fixture", 1L, 1), request);

        ArgumentCaptor<AiTestCaseAgentClient.ExistingSummary> summaryCaptor =
                ArgumentCaptor.forClass(AiTestCaseAgentClient.ExistingSummary.class);
        verify(agentClient).generateCall(eq(problem), eq(request), eq(spec), summaryCaptor.capture());
        JsonNode summary = objectMapper.valueToTree(summaryCaptor.getValue());
        assertThat(summary.path("existingCount").asInt()).isZero();
        assertThat(summary.path("inputHashes")).isEmpty();

        ArgumentCaptor<AiTestInputCandidateEntity> candidateCaptor =
                ArgumentCaptor.forClass(AiTestInputCandidateEntity.class);
        verify(candidateMapper).insert(candidateCaptor.capture());
        assertThat(candidateCaptor.getValue().getInputData()).isEmpty();
        assertThat(candidateCaptor.getValue().getValidationStatus())
                .isEqualTo(AiCandidateValidationStatus.READY.name());
        assertThat(generation.getStatus()).isEqualTo(AiGenerationStatus.SUCCEEDED.name());
    }

    @Test
    void rejectsNonEmptyInputForNoStdinProblemBeforeReferenceExecution() throws Exception {
        ProblemEntity problem = problem("");
        InputSpec spec = new InputSpec(List.of(), 1, 16, List.of());
        AiTestGenerationEntity generation = generation(problem, spec, 1);
        CreateAiTestGenerationDTO request = request(1, List.of("NORMAL"), false);
        stubTask(generation, problem);
        when(agentClient.generateCall(
                eq(problem), eq(request), eq(spec), any(AiTestCaseAgentClient.ExistingSummary.class)
        )).thenReturn(agentCall(List.of(candidate("NORMAL", "unexpected\n"))));

        service.execute(new com.example.problem.ai.task.AiTaskClaim(generation.getId(), "INPUT", "fixture", 1L, 1), request);

        ArgumentCaptor<AiTestInputCandidateEntity> candidateCaptor =
                ArgumentCaptor.forClass(AiTestInputCandidateEntity.class);
        verify(candidateMapper).insert(candidateCaptor.capture());
        assertThat(candidateCaptor.getValue().getValidationStatus())
                .isEqualTo(AiCandidateValidationStatus.SPEC_VIOLATION.name());
        verify(referenceSolutionService, never()).deriveExpectedOutputs(any(), anyList());
    }

    private void stubTask(AiTestGenerationEntity generation, ProblemEntity problem) {
        when(generationMapper.selectById(generation.getId())).thenReturn(generation);
        when(problemService.getProblemEntity(generation.getProblemKey())).thenReturn(problem);
    }

    private void stubReadyOutputs(ProblemEntity problem) {
        when(referenceSolutionService.deriveExpectedOutputs(eq(problem), anyList())).thenAnswer(invocation -> {
            List<AiTestInputCandidateEntity> candidates = invocation.getArgument(1);
            return candidates.stream()
                    .map(candidate -> new ReferenceSolutionService.ExpectedOutput(
                            candidate.getId(),
                            "expected\n",
                            AiCandidateValidationStatus.READY.name(),
                            "AGREED",
                            "oracle-fingerprint",
                            null
                    ))
                    .toList();
        });
    }

    private AiTestCaseAgentClient.AgentCall<List<AiTestCaseAgentClient.GeneratedCandidate>> agentCall(
            List<AiTestCaseAgentClient.GeneratedCandidate> candidates
    ) {
        return new AiTestCaseAgentClient.AgentCall<>(candidates, "prompt", "response", 10, 20, 30L);
    }

    private AiTestCaseAgentClient.GeneratedCandidate candidate(String category, String inputData) {
        return new AiTestCaseAgentClient.GeneratedCandidate(category, inputData, "explanation", List.of("risk"));
    }

    private ProblemEntity problem(String sampleInput) {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("workflow-problem");
        problem.setTitle("Workflow problem");
        problem.setDescription("Generate useful cases.");
        problem.setInputDescription("Input description");
        problem.setOutputDescription("Output description");
        problem.setConstraintsText("Constraints");
        problem.setSampleInput(sampleInput);
        problem.setSampleOutput("sample output\n");
        problem.setUpdatedAt(LocalDateTime.of(2026, 8, 14, 10, 0));
        return problem;
    }

    private AiTestGenerationEntity generation(ProblemEntity problem, InputSpec spec, int requestedCount)
            throws Exception {
        AiTestGenerationEntity generation = new AiTestGenerationEntity();
        generation.setId("generation-1");
        generation.setProblemId(problem.getId());
        generation.setProblemKey(problem.getProblemKey());
        generation.setStatus(AiGenerationStatus.QUEUED.name());
        generation.setRequestedCount(requestedCount);
        generation.setGeneratedCount(0);
        generation.setValidCount(0);
        generation.setProblemVersionHash(problemVersionHash(problem));
        generation.setInputSpec(objectMapper.writeValueAsString(spec));
        generation.setWarnings("[]");
        return generation;
    }

    private CreateAiTestGenerationDTO request(int count, List<String> categories, boolean avoidExistingCases) {
        CreateAiTestGenerationDTO request = new CreateAiTestGenerationDTO();
        request.setCaseCount(count);
        request.setStrategy("BALANCED");
        request.setCategories(categories);
        request.setAvoidExistingCases(avoidExistingCases);
        return request;
    }

    private InputSpec oneIntegerSpec(long min, long max) {
        return new InputSpec(
                List.of(new InputSpec.LineRule(
                        "1",
                        List.of(new InputSpec.TokenRule("INT", min, max))
                )),
                1,
                64,
                List.of()
        );
    }

    private InputSpec oneStringSpec() {
        return new InputSpec(
                List.of(new InputSpec.LineRule("1", List.of(stringToken()))),
                1,
                256,
                List.of()
        );
    }

    private InputSpec.TokenRule stringToken() {
        return new InputSpec.TokenRule("STRING", 1L, 100L);
    }

    private String canonicalHash(String input) throws Exception {
        return sha256(TestCaseInputNormalizer.canonicalizeForDuplicateCheck(input));
    }

    private String problemVersionHash(ProblemEntity problem) throws Exception {
        return sha256(String.join("|",
                nullToEmpty(problem.getProblemKey()),
                nullToEmpty(problem.getTitle()),
                nullToEmpty(problem.getDescription()),
                nullToEmpty(problem.getInputDescription()),
                nullToEmpty(problem.getOutputDescription()),
                nullToEmpty(problem.getConstraintsText()),
                nullToEmpty(problem.getSampleInput()),
                nullToEmpty(problem.getSampleOutput()),
                String.valueOf(problem.getUpdatedAt())
        ));
    }

    private String sha256(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
