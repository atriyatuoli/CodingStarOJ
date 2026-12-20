package com.example.problem.service.impl;

import com.example.problem.service.impl.AiProblemGenerationServiceImpl;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.exception.BusinessException;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.dto.CreateAiProblemGenerationDTO;
import com.example.pojo.dto.PublishAiProblemGenerationDTO;
import com.example.pojo.dto.SaveProblemDTO;
import com.example.pojo.entity.AiProblemGenerationEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.AiProblemGenerationStatus;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.ProblemDifficulty;
import com.example.pojo.enums.ProblemPublicationStatus;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.AiProblemGenerationPublicationVO;
import com.example.pojo.vo.AiProblemGenerationHealthVO;
import com.example.pojo.vo.AiProblemGenerationVO;
import com.example.pojo.vo.ProblemAdminVO;
import com.example.pojo.vo.ProblemMetadataVO;
import com.example.pojo.vo.ProblemSolutionVO;
import com.example.problem.ai.AiProblemGenerationAgentClient;
import com.example.common.web.auth.CurrentUser;
import com.example.judge.api.SandboxExecutionService;
import com.example.clients.judge.SandboxSlots;
import com.example.problem.mapper.AiProblemGenerationMapper;
import com.example.problem.service.ProblemMetadataService;
import com.example.problem.service.ProblemTagCatalogService;
import com.example.pojo.entity.KnowledgeTagEntity;
import com.example.problem.service.ProblemService;
import com.example.problem.service.ProblemSolutionService;
import com.example.problem.service.ProblemTestCaseService;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiProblemGenerationServiceImplTests {
    private static final String GENERATION_ID = "apg_test";
    private static final String PROBLEM_KEY = "P00001";
    private static final String VERSION = "candidate-v1";
    private static final String PUBLICATION_KEY = "publish-request-1";
    private static final long OWNER_ID = 11L;
    private static final long PROBLEM_ID = 77L;

    @Mock
    private AiProblemGenerationMapper generationMapper;
    @Mock
    private AiProblemGenerationAgentClient agentClient;
    @Mock
    private ProblemService problemService;
    @Mock
    private ProblemMetadataService metadataService;
    @Mock
    private ProblemTagCatalogService tagCatalog;
    @Mock
    private ProblemSolutionService solutionService;
    @Mock
    private ProblemTestCaseService testCaseService;
    @Mock
    private CurrentUserAccess userService;
    @Mock
    private SandboxExecutionService sandbox;
    @Mock
    private SandboxSlots sandboxSlots;

    @Mock private com.example.problem.ai.task.AiTaskStore tasks;

    private final ObjectMapper objectMapper = JsonMapper.builderWithJackson2Defaults().build();
    private AiProblemGenerationServiceImpl service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                AiProblemGenerationEntity.class
        );
        AiGenerationProperties properties = new AiGenerationProperties();
        properties.setMaxCaseCount(20);
        service = new AiProblemGenerationServiceImpl(
                generationMapper,
                agentClient,
                problemService,
                metadataService,
                tagCatalog,
                solutionService,
                testCaseService,
                userService,
                properties,
                objectMapper,
                sandbox,
                sandboxSlots, tasks
        );
    }

    @Test
    void healthReportsBothAgentAndSandboxAsAvailable() {
        when(agentClient.isReady()).thenReturn(true);

        AiProblemGenerationHealthVO result = service.health();

        assertThat(result.getStatus()).isEqualTo("UP");
        assertThat(result.getMessage()).isEqualTo("Agent 与判题沙箱已就绪，尚未验证模型能力");
        verify(agentClient).isReady();
        verify(sandbox).requireReady();
    }

    @Test
    void healthReportsAnUnavailableAgentWithoutProbingTheSandbox() {
        when(agentClient.isReady()).thenReturn(false);

        AiProblemGenerationHealthVO result = service.health();

        assertThat(result.getStatus()).isEqualTo("DOWN");
        assertThat(result.getMessage()).isEqualTo("Agent 暂不可用");
        verify(agentClient).isReady();
        verifyNoInteractions(sandbox);
    }

    @Test
    void healthReportsAnUnavailableSandboxWithoutLeakingInternalDetails() {
        when(agentClient.isReady()).thenReturn(true);
        doThrow(new IllegalStateException("remote docker url and credentials")).when(sandbox).requireReady();

        AiProblemGenerationHealthVO result = service.health();

        assertThat(result.getStatus()).isEqualTo("DOWN");
        assertThat(result.getMessage()).isEqualTo("判题沙箱暂不可用");
        verify(agentClient).isReady();
        verify(sandbox).requireReady();
        assertThat(result.getMessage()).doesNotContain("remote docker", "credentials");
    }

    @Test
    void createsFromKnowledgePointsAloneUsingCatalogNames() {
        var request = createRequest();
        request.setTopicHint("");
        request.setTagCodes(List.of("prefix_sum"));
        var tag = new KnowledgeTagEntity();
        tag.setCode("PREFIX_SUM");
        tag.setDisplayName("前缀和");
        when(tagCatalog.resolveActive(request.getTagCodes())).thenReturn(List.of(tag));
        when(userService.requireCurrentUser()).thenReturn(teacher(OWNER_ID));
        service.create(request, null);
        var saved = ArgumentCaptor.forClass(AiProblemGenerationEntity.class);
        verify(generationMapper).insert(saved.capture());
        assertThat(saved.getValue().getTopicHint()).contains("前缀和");
        assertThat(saved.getValue().getTagCodes()).isEqualTo("PREFIX_SUM");
    }

    @Test
    void listsOnlyTeacherSummariesWithStablePagination() {
        when(userService.requireCurrentUser()).thenReturn(teacher(OWNER_ID));
        when(generationMapper.selectList(any())).thenAnswer(call -> {
            var query = (com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<?>) call.getArgument(0);
            assertThat(query.getSqlSegment()).contains("user_id =", "created_at DESC", "id DESC", "LIMIT 11 OFFSET 10");
            assertThat(query.getParamNameValuePairs()).containsValue(OWNER_ID);
            assertThat(query.getSqlSelect()).doesNotContain("package_json", "additional_requirements");
            return java.util.Collections.nCopies(11, reviewTask());
        });
        var page = service.listMine(2);
        assertThat(page.hasMore()).isTrue();
        assertThat(page.items()).hasSize(10);
        assertThat(page.items().getFirst().generationId()).isEqualTo(GENERATION_ID);
        assertThatThrownBy(() -> service.listMine(0)).isInstanceOf(BusinessException.class);
    }

    @Test
    void studentsCannotListGenerationHistory() {
        when(userService.requireCurrentUser()).thenReturn(new CurrentUser(OWNER_ID, "student", "Student", UserRole.STUDENT));
        assertThatThrownBy(() -> service.listMine(1)).isInstanceOf(BusinessException.class);
    }

    @Test
    void reviewMatchesPurposesToNonSampleIndicesOnlyForTheVerifiedVersion() {
        var task = reviewTask();
        task.setPackageJson("""
                {"problem":{"title":"test"},"generatorPlan":{"cases":[
                  {"category":"BOUNDARY","rationale":"edge"},{"category":"RANDOM","rationale":"mix"}]}}
                """);
        when(generationMapper.selectById(GENERATION_ID)).thenReturn(task);
        when(userService.requireCurrentUser()).thenReturn(teacher(OWNER_ID));
        var cases = materializedCases();
        stubMaterializedSnapshot(draftProblem(), cases.reversed());
        task.setCandidateVersion(service.materializedCandidateVersion(task, PROBLEM_KEY));
        var purposes = service.reviewDetail(GENERATION_ID).getPreview().getCasePurposes();
        assertThat(purposes).hasSize(2);
        assertThat(purposes.getFirst().caseIndex()).isEqualTo(3);
        assertThat(purposes.getFirst().rationale()).isEqualTo("edge");
        assertThat(purposes.getLast().caseIndex()).isEqualTo(4);
        cases.getLast().setInputData("changed");
        assertThat(service.reviewDetail(GENERATION_ID).getPreview().getCasePurposes()).isEmpty();
    }

    @Test
    void reviewPageOnlyRevealsPrimaryToOwnerDuringReview() throws Exception {
        var task = reviewTask();
        task.setPackageJson(reviewPackageJson());
        when(generationMapper.selectById(GENERATION_ID)).thenReturn(task);
        when(userService.requireCurrentUser()).thenReturn(teacher(OWNER_ID));
        var preview = service.reviewDetail(GENERATION_ID).getPreview();
        assertThat(preview.getReferences()).singleElement().satisfies(ref ->
                assertThat(ref.sourceCode()).isEqualTo("SECRET_PRIMARY_SOURCE"));
        assertThat(preview.getProof()).isEqualTo("Proof");
        task.setStatus("PUBLISHED");
        assertThat(service.get(GENERATION_ID).getPreview().getReferences()).isNull();
        assertThat(service.reviewDetail(GENERATION_ID).getPreview().getReferences()).hasSize(1);
        task.setStatus("REVIEW_REQUIRED");
        when(userService.requireCurrentUser()).thenReturn(teacher(OWNER_ID + 1));
        assertThatThrownBy(() -> service.reviewDetail(GENERATION_ID)).isInstanceOf(BusinessException.class);
    }

    @Test
    void privateApprovedPreviewSurvivesRepairsAndFailures() {
        var task = reviewTask();
        task.setPackageJson(reviewPackageJson());
        when(generationMapper.selectById(GENERATION_ID)).thenReturn(task);
        when(userService.requireCurrentUser()).thenReturn(teacher(OWNER_ID));
        task.setStatus("DRAFT_REVIEW");
        var approved = service.reviewDetail(GENERATION_ID).getPreview();
        approved.setApprovedDraft(true);
        when(tasks.approvedPreview(GENERATION_ID)).thenReturn(approved);
        task.setPackageJson(reviewPackageJson().replace("Generated Sum", "Later revision"));
        for (String state : List.of("QUEUED", "GENERATING", "VALIDATING", "FAILED", "UNCERTAIN", "EXPIRED")) {
            task.setStatus(state);
            assertThat(service.get(GENERATION_ID).getPreview()).isNull();
            var preview = service.reviewDetail(GENERATION_ID).getPreview();
            assertThat(preview.getTitle()).isEqualTo("Generated Sum");
            assertThat(preview.getReferences()).hasSize(1);
            assertThat(preview.getCasePurposes()).isNull();
        }
        when(tasks.approvedPreview(GENERATION_ID)).thenReturn(null);
        assertThat(service.reviewDetail(GENERATION_ID).getPreview()).isNull();
    }

    @Test
    void creatorReceivesOnlyTheSafeReviewPreview() throws Exception {
        AiProblemGenerationEntity task = reviewTask();
        // Keep this assertion independent of the application Jackson Java-time module.
        task.setCreatedAt(null);
        task.setStartedAt(null);
        task.setFinishedAt(null);
        task.setPackageJson(reviewPackageJson());
        when(generationMapper.selectById(GENERATION_ID)).thenReturn(task);
        when(userService.requireCurrentUser()).thenReturn(teacher(OWNER_ID));

        AiProblemGenerationVO result = service.get(GENERATION_ID);

        assertThat(result.getStatus()).isEqualTo(AiProblemGenerationStatus.REVIEW_REQUIRED);
        assertThat(result.getVersion()).isEqualTo(VERSION);
        assertThat(result.getPreview()).isNotNull();
        assertThat(result.getPreview().getTitle()).isEqualTo("Generated Sum");
        assertThat(result.getPreview().getSamples()).hasSize(2);
        assertThat(result.getPreview().getSamples().get(1).getOutputData()).isEqualTo("9\n");
        assertThat(result.getValidationReport()).contains("公开样例 2 组");
        assertThat(result.getValidationSummary()).contains("正式测试 1 个");

        String serialized = objectMapper.writeValueAsString(result);
        assertThat(serialized)
                .doesNotContain("SECRET_PRIMARY_SOURCE")
                .doesNotContain("SECRET_INDEPENDENT_SOURCE")
                .doesNotContain("SECRET_VALIDATOR_SOURCE")
                .doesNotContain("SECRET_HIDDEN_INPUT");
    }

    @Test
    void otherTeacherCannotReadTheGenerationPreview() {
        AiProblemGenerationEntity task = reviewTask();
        // Keep this assertion independent of the application Jackson Java-time module.
        task.setCreatedAt(null);
        task.setStartedAt(null);
        task.setFinishedAt(null);
        task.setPackageJson(reviewPackageJson());
        when(generationMapper.selectById(GENERATION_ID)).thenReturn(task);
        when(userService.requireCurrentUser()).thenReturn(teacher(OWNER_ID + 1));

        assertThatThrownBy(() -> service.get(GENERATION_ID))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(404));
    }

    @Test
    void publishRejectsConfirmFalse() {
        AiProblemGenerationEntity task = reviewTask();
        stubLockedTaskForOwner(task);

        assertThatThrownBy(() -> service.publish(
                GENERATION_ID,
                publishRequest(VERSION, false),
                PUBLICATION_KEY
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(400));

        verifyNoInteractions(problemService);
    }

    @Test
    void publishRejectsTaskOutsideReviewRequired() {
        AiProblemGenerationEntity task = reviewTask();
        task.setStatus(AiProblemGenerationStatus.VALIDATING.name());
        stubLockedTaskForOwner(task);

        assertThatThrownBy(() -> service.publish(
                GENERATION_ID,
                publishRequest(VERSION, true),
                PUBLICATION_KEY
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));

        verifyNoInteractions(problemService);
    }

    @Test
    void publishRejectsAStaleCandidateVersion() {
        AiProblemGenerationEntity task = reviewTask();
        stubLockedTaskForOwner(task);

        assertThatThrownBy(() -> service.publish(
                GENERATION_ID,
                publishRequest("candidate-v0", true),
                PUBLICATION_KEY
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));

        verifyNoInteractions(problemService);
    }

    @Test
    void publishRejectsDraftWithoutAnActiveReferenceSolution() {
        AiProblemGenerationEntity task = reviewTask();
        ProblemEntity problem = draftProblem();
        stubLockedTaskForOwner(task);
        when(problemService.lockProblemForUpdate(PROBLEM_KEY)).thenReturn(problem);
        when(problemService.hasActiveReferenceSolution(PROBLEM_ID)).thenReturn(false);

        assertThatThrownBy(() -> service.publish(
                GENERATION_ID,
                publishRequest(VERSION, true),
                PUBLICATION_KEY
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));

        verify(problemService, never()).publishProblem(anyString());
    }

    @Test
    void publishTransitionsTheReadyDraftAndTaskToPublished() {
        AiProblemGenerationEntity task = reviewTask();
        ProblemEntity problem = draftProblem();
        stubLockedTaskForOwner(task);
        String version = stubReadyDraft(task, problem);
        when(problemService.publishProblem(PROBLEM_KEY)).thenReturn(true);
        when(generationMapper.update(
                isNull(),
                any(LambdaUpdateWrapper.class)
        )).thenReturn(1);

        AiProblemGenerationPublicationVO result = service.publish(
                GENERATION_ID,
                publishRequest(version, true),
                PUBLICATION_KEY
        );

        assertThat(result.getStatus()).isEqualTo(AiProblemGenerationStatus.PUBLISHED);
        assertThat(result.getProblemKey()).isEqualTo(PROBLEM_KEY);
        assertThat(result.getProblemId()).isEqualTo(PROBLEM_ID);
        assertThat(result.getVersion()).isEqualTo(version);
        assertThat(task.getStatus()).isEqualTo(AiProblemGenerationStatus.PUBLISHED.name());
        assertThat(task.getPublicationIdempotencyKey()).isEqualTo(PUBLICATION_KEY);
        assertThat(task.getPublishedBy()).isEqualTo(OWNER_ID);
        assertThat(task.getPublishedAt()).isNotNull();
        verify(problemService).publishProblem(PROBLEM_KEY);
        verify(generationMapper).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void publishRejectsAConditionalTaskUpdateConflict() {
        AiProblemGenerationEntity task = reviewTask();
        ProblemEntity problem = draftProblem();
        stubLockedTaskForOwner(task);
        String version = stubReadyDraft(task, problem);
        when(problemService.publishProblem(PROBLEM_KEY)).thenReturn(true);
        when(generationMapper.update(
                isNull(),
                any(LambdaUpdateWrapper.class)
        )).thenReturn(0);

        assertThatThrownBy(() -> service.publish(
                GENERATION_ID,
                publishRequest(version, true),
                PUBLICATION_KEY
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));

        assertThat(task.getStatus()).isEqualTo(AiProblemGenerationStatus.REVIEW_REQUIRED.name());
        verify(problemService).publishProblem(PROBLEM_KEY);
    }

    @Test
    void materializedContentChangeInvalidatesTheReviewedVersion() {
        AiProblemGenerationEntity task = reviewTask();
        ProblemEntity problem = draftProblem();
        stubLockedTaskForOwner(task);
        List<TestCaseEntity> cases = materializedCases();
        String version = stubReadyDraft(task, problem, cases);
        cases.getLast().setExpectedOutput("580\n");

        assertThatThrownBy(() -> service.publish(
                GENERATION_ID,
                publishRequest(version, true),
                PUBLICATION_KEY
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409))
                .hasMessageContaining("Candidate content changed after validation");

        verify(problemService, never()).publishProblem(anyString());
        verify(generationMapper, never()).update(any(), any());
    }

    @Test
    void onlyTheUnchangedTeacherReviewedPackageProvidesAnInputValidator() {
        var task = publishedTask();
        task.setPackageJson("{\"validator\":{\"language\":\"CPP17\",\"sourceCode\":\"reviewed validator\"}}");
        var problem = draftProblem();
        stubMaterializedSnapshot(problem, materializedCases());
        task.setCandidateVersion(service.materializedCandidateVersion(task, PROBLEM_KEY));
        problem.setPublicationStatus("PUBLISHED");
        when(generationMapper.selectList(any())).thenReturn(List.of(task));
        assertThat(service.approvedInputValidator(PROBLEM_ID, PROBLEM_KEY)).isEqualTo("reviewed validator");
        problem.setInputDescription("Different input format");
        assertThat(service.approvedInputValidator(PROBLEM_ID, PROBLEM_KEY)).isNull();
    }

    @Test
    void publishedRetryWithTheSameVersionAndIdempotencyKeyIsIdempotent() {
        AiProblemGenerationEntity task = publishedTask();
        stubLockedTaskForOwner(task);

        AiProblemGenerationPublicationVO result = service.publish(
                GENERATION_ID,
                publishRequest(VERSION, true),
                PUBLICATION_KEY
        );

        assertThat(result.getStatus()).isEqualTo(AiProblemGenerationStatus.PUBLISHED);
        assertThat(result.getVersion()).isEqualTo(VERSION);
        verifyNoInteractions(problemService);
        verify(generationMapper, never()).update(any(), any());
    }

    @Test
    void publishedRetryWithADifferentVersionIsRejected() {
        AiProblemGenerationEntity task = publishedTask();
        stubLockedTaskForOwner(task);

        assertThatThrownBy(() -> service.publish(
                GENERATION_ID,
                publishRequest("candidate-v2", true),
                PUBLICATION_KEY
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));

        verifyNoInteractions(problemService);
    }

    @Test
    void publishedRetryWithADifferentIdempotencyKeyIsRejected() {
        AiProblemGenerationEntity task = publishedTask();
        stubLockedTaskForOwner(task);

        assertThatThrownBy(() -> service.publish(
                GENERATION_ID,
                publishRequest(VERSION, true),
                "publish-request-2"
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));

        verifyNoInteractions(problemService);
    }

    @Test
    void publishRejectsFalseFromTheProblemPublicationBoundary() {
        AiProblemGenerationEntity task = reviewTask();
        ProblemEntity problem = draftProblem();
        stubLockedTaskForOwner(task);
        String version = stubReadyDraft(task, problem);
        when(problemService.publishProblem(PROBLEM_KEY)).thenReturn(false);

        assertThatThrownBy(() -> service.publish(
                GENERATION_ID,
                publishRequest(version, true),
                PUBLICATION_KEY
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));

        assertThat(task.getStatus()).isEqualTo(AiProblemGenerationStatus.REVIEW_REQUIRED.name());
        verify(generationMapper, never()).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "'JAVA21,C17,PYTHON3,CPP17',CPP17", "'PYTHON3,C17,JAVA21',JAVA21", "'PYTHON3,C17',C17", "PYTHON3,PYTHON3"
    })
    void draftRequestsOnlyOneReferenceLanguage(String selected, String expected) {
        var task = queuedTask();
        stubWorkerClaim(task);
        task.setTargetLanguages(selected);
        task.setPackageJson(null);
        when(agentClient.draft(any())).thenThrow(new BusinessException(503, "stop after dispatch"));
        assertThatThrownBy(() -> service.execute(new com.example.problem.ai.task.AiTaskClaim(
                GENERATION_ID, "PROBLEM", "fixture", 1L, 1))).hasMessage("stop after dispatch");
        var request = ArgumentCaptor.forClass(CreateAiProblemGenerationDTO.class);
        verify(agentClient).draft(request.capture());
        assertThat(request.getValue().getTargetLanguages()).containsExactly(expected);
        assertThat(task.getTargetLanguages()).isEqualTo(selected);
    }

    @Test
    void successfulExecutionEndsInReviewRequiredAndNeverPublishesTheDraft() throws Exception {
        AiProblemGenerationEntity task = queuedTask();
        task.setTargetLanguages("CPP17,JAVA21,C17,PYTHON3");
        task.setTagCodes("DP,PREFIX_SUM");
        stubWorkerClaim(task);
        var pack = generatedPackage().withReview(objectMapper.createObjectNode().put("pendingSandbox",true));
        ProblemAdminVO draft = draftView();
        ProblemEntity problem = draftProblem();
        when(generationMapper.selectById(GENERATION_ID)).thenReturn(task);
        when(agentClient.generateTests(any(), anyString())).thenReturn(pack);
        when(problemService.createProblemDraft(any(SaveProblemDTO.class))).thenReturn(draft);
        when(problemService.getProblemEntity(PROBLEM_KEY)).thenReturn(problem);
        when(problemService.hasActiveReferenceSolution(PROBLEM_ID)).thenReturn(true);
        when(problemService.getProblemForManagement(PROBLEM_KEY)).thenReturn(draft);
        when(problemService.getProblemEntityIncludingArchived(PROBLEM_KEY)).thenReturn(problem);
        stubMaterializedSnapshot(problem, materializedCases());
        executeSandboxWorkInline();
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), eq(Language.CPP17), anyString()))
                .thenReturn(successfulCompilation());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(successfulRun());

        service.execute(new com.example.problem.ai.task.AiTaskClaim(GENERATION_ID, "PROBLEM", "fixture", 1L, 1));

        ArgumentCaptor<SaveProblemDTO> draftRequest = ArgumentCaptor.forClass(SaveProblemDTO.class);
        verify(problemService).createProblemDraft(draftRequest.capture());
        var metadata = ArgumentCaptor.forClass(com.example.pojo.dto.ProblemMetadataDTO.class);
        verify(metadataService).updateMetadata(eq(PROBLEM_KEY), metadata.capture());
        assertThat(metadata.getValue().getTagCodes()).containsExactly("DP", "PREFIX_SUM");
        assertThat(draftRequest.getValue().getProblemKey()).isNull();
        assertThat(draftRequest.getValue().getSupportedLanguages())
                .containsExactly(Language.CPP17, Language.JAVA21, Language.C17, Language.PYTHON3);
        var agentRequest = ArgumentCaptor.forClass(CreateAiProblemGenerationDTO.class);
        verify(agentClient).generateTests(agentRequest.capture(), anyString());
        assertThat(agentRequest.getValue().getTargetLanguages()).containsExactly("CPP17");
        assertThat(task.getStatus()).isEqualTo(AiProblemGenerationStatus.REVIEW_REQUIRED.name());
        assertThat(task.getStage()).isEqualTo("REVIEW_PREPARATION");
        assertThat(task.getCandidateVersion()).isNotBlank();
        assertThat(task.getProblemKey()).isEqualTo(PROBLEM_KEY);
        assertThat(task.getProblemId()).isEqualTo(PROBLEM_ID);
        assertThat(task.getFinishedAt()).isNotNull();
        assertThat(problem.getPublicationStatus()).isEqualTo(ProblemPublicationStatus.DRAFT.name());
        verify(problemService, never()).createProblem(any(SaveProblemDTO.class));
        verify(problemService, never()).publishProblem(anyString());
        verify(problemService, never()).archiveProblem(anyString());
        verify(solutionService, times(2)).save(eq(PROBLEM_KEY), any());
        verify(testCaseService, times(2)).create(eq(PROBLEM_KEY), any());
        var ordered = org.mockito.Mockito.inOrder(solutionService,testCaseService,agentClient);
        ordered.verify(solutionService).save(eq(PROBLEM_KEY),any());
        ordered.verify(testCaseService,times(2)).create(eq(PROBLEM_KEY),any());
        ordered.verify(solutionService).save(eq(PROBLEM_KEY),any());
        verify(agentClient, never()).reviewChecked(any(), any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyBoolean());
        var report = objectMapper.readTree(task.getPackageJson()).path("review");
        assertThat(report.has("approved")).isFalse();
        assertThat(report.path("differentialPassed").asBoolean()).isTrue();
        verify(generationMapper, times(9)).update(isNull(), any(LambdaUpdateWrapper.class));
        var events = ArgumentCaptor.forClass(com.example.problem.ai.ProblemStage.class);
        verify(tasks,org.mockito.Mockito.atLeastOnce()).recordQuality(any(),events.capture());
        assertThat(events.getAllValues()).filteredOn(e -> e.status().equals("COMPLETED"))
                .extracting(e -> e.stage() + ":" + e.quality().completed())
                .containsExactly("GENERATE_INPUTS:2","MATERIALIZE:1","INPUT_VALIDATION:4","TEST_DATA_CHECK:2","DIFFERENTIAL_CHECK:1");
    }

    @Test
    void checksGoDirectlyToTeacherWithoutSemanticRepair() throws Exception {
        var task = queuedTask();
        stubWorkerClaim(task);
        var pack = generatedPackage().withReview(objectMapper.createObjectNode().put("pendingSandbox",true));
        var claim = new com.example.problem.ai.task.AiTaskClaim(GENERATION_ID, "PROBLEM", "fixture", 1L, 1);
        when(agentClient.generateTests(any(), anyString())).thenReturn(pack);
        when(problemService.createProblemDraft(any())).thenReturn(draftView());
        when(problemService.getProblemEntity(anyString())).thenAnswer(i -> draftProblem(i.getArgument(0)));
        when(problemService.hasActiveReferenceSolution(PROBLEM_ID)).thenReturn(true);
        when(problemService.getProblemForManagement(anyString())).thenAnswer(i -> draftView(i.getArgument(0)));
        when(problemService.getProblemEntityIncludingArchived(anyString())).thenAnswer(i -> draftProblem(i.getArgument(0)));
        when(problemService.listTestCases(PROBLEM_ID)).thenReturn(materializedCases());
        when(solutionService.list(anyString())).thenReturn(materializedSolutions());
        when(metadataService.getMetadata(anyString())).thenReturn(materializedMetadata());
        executeSandboxWorkInline();
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class),eq(Language.CPP17),anyString()))
                .thenReturn(successfulCompilation());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString(),anyLong(),anyLong()))
                .thenReturn(successfulRun());
        service.execute(claim);
        verify(testCaseService,times(2)).create(eq(PROBLEM_KEY),any());
        verify(agentClient,never()).reviewChecked(any(), any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyBoolean());
        verify(problemService,never()).archiveProblem(anyString());
        verify(tasks,never()).invalidateTargets(any(),any());
        verify(agentClient,never()).repair(any(),any(),any(),anyString(),any());
        assertThat(task.getStatus()).isEqualTo("REVIEW_REQUIRED");
        assertThat(task.getProblemKey()).isEqualTo(PROBLEM_KEY);
        verify(problemService,never()).publishProblem(anyString());
    }

    @Test
    void deterministicSampleMismatchRequestsOneTargetedRepairAndMaterializesANewKey() throws Exception {
        AiProblemGenerationEntity task = queuedTask();
        stubWorkerClaim(task);
        AiProblemGenerationAgentClient.GeneratedPackage pack = generatedPackage();
        String repairedKey = "P00002";
        when(agentClient.generateTests(any(), anyString())).thenReturn(pack);
        when(agentClient.repair(
                any(CreateAiProblemGenerationDTO.class),
                eq(pack),
                any(),
                anyString(),
                any()
        )).thenReturn(pack);
        when(problemService.createProblemDraft(any(SaveProblemDTO.class))).thenReturn(draftView(PROBLEM_KEY), draftView(repairedKey));
        when(problemService.getProblemEntity(anyString())).thenAnswer(invocation ->
                draftProblem(invocation.getArgument(0)));
        when(problemService.hasActiveReferenceSolution(PROBLEM_ID)).thenReturn(true);
        when(problemService.getProblemForManagement(anyString())).thenAnswer(invocation ->
                draftView(invocation.getArgument(0)));
        when(problemService.getProblemEntityIncludingArchived(anyString())).thenAnswer(invocation ->
                draftProblem(invocation.getArgument(0)));
        when(problemService.listTestCases(PROBLEM_ID)).thenReturn(materializedCases());
        when(solutionService.list(anyString())).thenReturn(materializedSolutions());
        when(metadataService.getMetadata(anyString())).thenReturn(materializedMetadata());
        when(solutionService.save(anyString(), any()))
                .thenThrow(new BusinessException(422, "Solution output does not match sample #2"))
                .thenReturn(new ProblemSolutionVO(), new ProblemSolutionVO());
        executeSandboxWorkInline();
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), eq(Language.CPP17), anyString()))
                .thenReturn(successfulCompilation());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(successfulRun());

        service.execute(new com.example.problem.ai.task.AiTaskClaim(GENERATION_ID, "PROBLEM", "fixture", 1L, 1));

        ArgumentCaptor<SaveProblemDTO> drafts = ArgumentCaptor.forClass(SaveProblemDTO.class);
        verify(problemService, times(2)).createProblemDraft(drafts.capture());
        assertThat(drafts.getAllValues().get(0).getProblemKey()).isNull();
        assertThat(drafts.getAllValues().get(1).getProblemKey()).isNull();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> targets = ArgumentCaptor.forClass(List.class);
        verify(agentClient).repair(
                any(CreateAiProblemGenerationDTO.class),
                eq(pack),
                any(),
                anyString(),
                targets.capture()
        );
        assertThat(targets.getValue()).containsExactly("DRAFT", "SOLUTIONS");
        verify(problemService).archiveProblem(PROBLEM_KEY);
        verify(solutionService).save(eq(PROBLEM_KEY), any());
        verify(solutionService, times(2)).save(eq(repairedKey), any());
        assertThat(task.getStatus()).isEqualTo(AiProblemGenerationStatus.REVIEW_REQUIRED.name());
        assertThat(task.getProblemKey()).isEqualTo(repairedKey);
        assertThat(task.getCandidateVersion()).isNotBlank();
        verify(problemService, never()).publishProblem(anyString());
    }

    @Test
    void sequentialSampleAndJudgeCaseFailuresReceiveTwoBoundedTargetedRepairs() throws Exception {
        AiProblemGenerationEntity task = queuedTask();
        stubWorkerClaim(task);
        AiProblemGenerationAgentClient.GeneratedPackage pack = generatedPackage();
        when(agentClient.generateTests(any(), anyString())).thenReturn(pack);
        when(agentClient.repair(
                any(CreateAiProblemGenerationDTO.class),
                any(AiProblemGenerationAgentClient.GeneratedPackage.class),
                any(),
                anyString(),
                any()
        )).thenReturn(pack);
        when(problemService.createProblemDraft(any(SaveProblemDTO.class))).thenReturn(draftView(PROBLEM_KEY), draftView("P00002"), draftView("P00003"));
        when(problemService.getProblemEntity(anyString())).thenAnswer(invocation ->
                draftProblem(invocation.getArgument(0)));
        when(problemService.hasActiveReferenceSolution(PROBLEM_ID)).thenReturn(true);
        when(problemService.getProblemForManagement(anyString())).thenAnswer(invocation ->
                draftView(invocation.getArgument(0)));
        when(problemService.getProblemEntityIncludingArchived(anyString())).thenAnswer(invocation ->
                draftProblem(invocation.getArgument(0)));
        when(problemService.listTestCases(PROBLEM_ID)).thenReturn(materializedCases());
        when(solutionService.list(anyString())).thenReturn(materializedSolutions());
        when(metadataService.getMetadata(anyString())).thenReturn(materializedMetadata());
        ProblemSolutionVO saved = new ProblemSolutionVO();
        when(solutionService.save(anyString(), any()))
                .thenThrow(new BusinessException(422, "Solution output does not match sample #2"))
                .thenReturn(saved)
                .thenThrow(new BusinessException(422, "Solution output does not match judge case 12"))
                .thenReturn(saved, saved);
        executeSandboxWorkInline();
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), eq(Language.CPP17), anyString()))
                .thenReturn(successfulCompilation());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(successfulRun());

        service.execute(new com.example.problem.ai.task.AiTaskClaim(GENERATION_ID, "PROBLEM", "fixture", 1L, 1));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> targets = ArgumentCaptor.forClass(List.class);
        verify(agentClient, times(2)).repair(
                any(CreateAiProblemGenerationDTO.class),
                any(AiProblemGenerationAgentClient.GeneratedPackage.class),
                any(),
                anyString(),
                targets.capture()
        );
        assertThat(targets.getAllValues().get(0)).containsExactly("DRAFT", "SOLUTIONS");
        assertThat(targets.getAllValues().get(1)).containsExactly("SOLUTIONS");
        verify(problemService, times(3)).createProblemDraft(any(SaveProblemDTO.class));
        verify(problemService, times(2)).archiveProblem(anyString());
        verify(solutionService, times(5)).save(anyString(), any());
        assertThat(task.getStatus()).isEqualTo(AiProblemGenerationStatus.REVIEW_REQUIRED.name());
        assertThat(task.getStage()).isEqualTo("REVIEW_PREPARATION");
        assertThat(task.getProblemKey()).isEqualTo("P00003");
        verify(problemService, never()).publishProblem(anyString());
    }
    @Test
    void failedMaterializationArchivesThePartialDraftAndNeverPublishesIt() {
        AiProblemGenerationEntity task = queuedTask();
        stubWorkerClaim(task);
        ProblemAdminVO draft = draftView();
        ProblemEntity problem = draftProblem();
        when(generationMapper.selectById(GENERATION_ID)).thenReturn(task);
        when(agentClient.generateTests(any(), anyString())).thenReturn(generatedPackage());
        when(problemService.createProblemDraft(any(SaveProblemDTO.class))).thenReturn(draft);
        when(problemService.getProblemEntity(PROBLEM_KEY)).thenReturn(problem);
        when(solutionService.save(eq(PROBLEM_KEY), any()))
                .thenThrow(new BusinessException(422, "primary solution was rejected"));

        assertThatThrownBy(() -> service.execute(new com.example.problem.ai.task.AiTaskClaim(
                GENERATION_ID, "PROBLEM", "fixture", 1L, 1))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("primary solution was rejected");

        verify(problemService).archiveProblem(PROBLEM_KEY);
        verify(problemService, never()).publishProblem(anyString());
        verify(testCaseService, never()).create(anyString(), any());
        verify(generationMapper, times(4)).update(isNull(), any(LambdaUpdateWrapper.class));
        verify(tasks).recordQuality(any(),org.mockito.ArgumentMatchers.argThat(e -> e.stage().equals("MATERIALIZE")
                && e.status().equals("FAILED") && e.quality().completed() == 0));
    }

    private CreateAiProblemGenerationDTO createRequest() {
        CreateAiProblemGenerationDTO request = new CreateAiProblemGenerationDTO();
        request.setTopicHint("prefix sums");
        request.setDifficulty("EASY");
        request.setTargetLanguages(List.of("CPP17"));
        request.setTestCaseCount(8);
        request.setAdditionalRequirements("");
        request.setSeed(7L);
        return request;
    }

    @Test
    void timedOutIndependentSolutionIsIdentifiedWithoutDisclosingCases() throws Exception {
        var task = queuedTask();
        stubWorkerClaim(task);
        var pack = generatedPackage();
        when(agentClient.generateTests(any(), anyString())).thenReturn(pack);
        when(problemService.createProblemDraft(any())).thenReturn(draftView());
        when(problemService.getProblemEntity(PROBLEM_KEY)).thenReturn(draftProblem());
        when(problemService.hasActiveReferenceSolution(PROBLEM_ID)).thenReturn(true);
        executeSandboxWorkInline();
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), eq(Language.CPP17), anyString()))
                .thenReturn(successfulCompilation());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(successfulRun());
        when(solutionService.save(eq(PROBLEM_KEY), any())).thenReturn(null)
                .thenThrow(new com.example.problem.ai.ReferenceFailure("private details",
                        com.example.problem.ai.ReferenceFailure.Scope.HIDDEN,
                        com.example.problem.ai.ReferenceFailure.Reason.TIME));
        when(tasks.repairLimitReached(0)).thenReturn(true);
        assertThatThrownBy(() -> service.execute(new com.example.problem.ai.task.AiTaskClaim(
                GENERATION_ID, "PROBLEM", "fixture", 1L, 1)))
                .hasMessage("REF_JAVA21_INDEPENDENT_HIDDEN_TIME");
        var events = ArgumentCaptor.forClass(com.example.problem.ai.ProblemStage.class);
        verify(tasks,org.mockito.Mockito.atLeastOnce()).recordQuality(any(), events.capture());
        var last = events.getAllValues().getLast();
        assertThat(last.stage()).isEqualTo("DIFFERENTIAL_CHECK");
        assertThat(last.rule()).isEqualTo("REF_JAVA21_INDEPENDENT_HIDDEN_TIME");
        assertThat(last.quality().completed()).isZero();
        assertThat(last.toString()).doesNotContain("private details");
    }

    private void stubWorkerClaim(AiProblemGenerationEntity task) {
        task.setPackageJson("{}");
        task.setCandidateVersion(cn.hutool.crypto.digest.DigestUtil.sha256Hex(
                "approved:" + cn.hutool.crypto.digest.DigestUtil.sha256Hex(task.getPackageJson())));
        task.setStatus(AiProblemGenerationStatus.GENERATING.name());
        when(generationMapper.selectById(GENERATION_ID)).thenReturn(task);
        when(generationMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        org.mockito.Mockito.lenient().doAnswer(call -> ((java.util.function.Supplier<?>) call.getArgument(1)).get())
                .when(tasks).write(any(), any(java.util.function.Supplier.class));
        org.mockito.Mockito.lenient().doAnswer(call -> { ((Runnable) call.getArgument(1)).run(); return null; })
                .when(tasks).write(any(), any(Runnable.class));
        org.mockito.Mockito.lenient().doAnswer(call -> ((java.util.function.Supplier<?>) call.getArgument(2)).get())
                .when(tasks).model(any(), anyString(), any(java.util.function.Supplier.class));
        org.mockito.Mockito.lenient().doAnswer(call -> { ((Runnable) call.getArgument(1)).run(); return null; })
                .when(tasks).finish(any(), any(Runnable.class));
    }

    private void stubLockedTaskForOwner(AiProblemGenerationEntity task) {
        when(userService.requireCurrentUser()).thenReturn(teacher(OWNER_ID));
        when(generationMapper.lockById(GENERATION_ID)).thenReturn(task);
    }

    private String stubReadyDraft(AiProblemGenerationEntity task, ProblemEntity problem) {
        return stubReadyDraft(task, problem, materializedCases());
    }

    private String stubReadyDraft(
            AiProblemGenerationEntity task,
            ProblemEntity problem,
            List<TestCaseEntity> cases
    ) {
        when(problemService.lockProblemForUpdate(PROBLEM_KEY)).thenReturn(problem);
        when(problemService.hasActiveReferenceSolution(PROBLEM_ID)).thenReturn(true);
        stubMaterializedSnapshot(problem, cases);
        String version = service.materializedCandidateVersion(task, PROBLEM_KEY);
        task.setCandidateVersion(version);
        return version;
    }

    private void stubMaterializedSnapshot(ProblemEntity problem, List<TestCaseEntity> cases) {
        when(problemService.getProblemEntityIncludingArchived(PROBLEM_KEY)).thenReturn(problem);
        when(problemService.listTestCases(PROBLEM_ID)).thenReturn(cases);
        when(solutionService.list(PROBLEM_KEY)).thenReturn(materializedSolutions());
        when(metadataService.getMetadata(PROBLEM_KEY)).thenReturn(materializedMetadata());
    }

    private void executeSandboxWorkInline() throws Exception {
        doAnswer(invocation -> ((Callable<?>) invocation.getArgument(0)).call())
                .when(sandboxSlots).call(any());
    }

    private CurrentUser teacher(long userId) {
        return new CurrentUser(userId, "teacher" + userId, "Teacher " + userId, UserRole.TEACHER);
    }

    private PublishAiProblemGenerationDTO publishRequest(String version, boolean confirm) {
        PublishAiProblemGenerationDTO request = new PublishAiProblemGenerationDTO();
        request.setVersion(version);
        request.setConfirm(confirm);
        return request;
    }

    private AiProblemGenerationEntity reviewTask() {
        AiProblemGenerationEntity task = queuedTask();
        task.setStatus(AiProblemGenerationStatus.REVIEW_REQUIRED.name());
        task.setStage("REVIEW_PREPARATION");
        task.setCandidateVersion(VERSION);
        task.setProblemKey(PROBLEM_KEY);
        task.setProblemId(PROBLEM_ID);
        task.setFinishedAt(LocalDateTime.now());
        return task;
    }

    private AiProblemGenerationEntity publishedTask() {
        AiProblemGenerationEntity task = reviewTask();
        task.setStatus(AiProblemGenerationStatus.PUBLISHED.name());
        task.setStage("PUBLICATION");
        task.setPublicationIdempotencyKey(PUBLICATION_KEY);
        task.setPublishedBy(OWNER_ID);
        task.setPublishedAt(LocalDateTime.now());
        return task;
    }

    private AiProblemGenerationEntity queuedTask() {
        AiProblemGenerationEntity task = new AiProblemGenerationEntity();
        task.setId(GENERATION_ID);
        task.setUserId(OWNER_ID);
        task.setStatus(AiProblemGenerationStatus.QUEUED.name());
        task.setStage("QUEUED");
        task.setTopicHint("Create an addition problem");
        task.setDifficulty("EASY");
        task.setTargetLanguages("CPP17,JAVA21");
        task.setRequestedTestCount(8);
        task.setAdditionalRequirements("");
        task.setSeedValue(123L);
        task.setCreatedAt(LocalDateTime.now());
        return task;
    }

    private ProblemEntity draftProblem() {
        return draftProblem(PROBLEM_KEY);
    }

    private ProblemEntity draftProblem(String problemKey) {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(PROBLEM_ID);
        problem.setProblemKey(problemKey);
        problem.setDifficulty(ProblemDifficulty.EASY.name());
        problem.setStatementFormat("MARKDOWN");
        problem.setStatementContent("Given two integers, output their sum.");
        problem.setTitle("Generated Sum");
        problem.setDescription("Add two integers.");
        problem.setInputDescription("Two integers a and b.");
        problem.setOutputDescription("Print a + b.");
        problem.setSampleInput("1 2\n");
        problem.setSampleOutput("3\n");
        problem.setConstraintsText("-1000 <= a, b <= 1000");
        problem.setTimeLimitMs(1000L);
        problem.setMemoryLimitMb(256L);
        problem.setSupportedLanguages("CPP17,JAVA21");
        problem.setArchived(false);
        problem.setPublicationStatus(ProblemPublicationStatus.DRAFT.name());
        return problem;
    }

    private List<TestCaseEntity> materializedCases() {
        return List.of(
                testCase(1L, 1, true, "1 2\n", "3\n"),
                testCase(2L, 2, true, "4 5\n", "9\n"),
                testCase(3L, 3, false, "-1000 1000\n", "0\n"),
                testCase(4L, 4, false, "123 456\n", "579\n")
        );
    }

    private TestCaseEntity testCase(
            long id,
            int caseIndex,
            boolean sample,
            String input,
            String expectedOutput
    ) {
        TestCaseEntity entity = new TestCaseEntity();
        entity.setId(id);
        entity.setProblemId(PROBLEM_ID);
        entity.setCaseIndex(caseIndex);
        entity.setSample(sample);
        entity.setInputData(input);
        entity.setExpectedOutput(expectedOutput);
        return entity;
    }

    private List<ProblemSolutionVO> materializedSolutions() {
        ProblemSolutionVO cpp = new ProblemSolutionVO();
        cpp.setId(1L);
        cpp.setLanguage(Language.CPP17);
        cpp.setVersion(1);
        cpp.setActive(true);
        cpp.setSourceCode("#include <iostream>\nint main(){long long a,b;std::cin>>a>>b;std::cout<<a+b<<'\\n';}");

        ProblemSolutionVO java = new ProblemSolutionVO();
        java.setId(2L);
        java.setLanguage(Language.JAVA21);
        java.setVersion(1);
        java.setActive(true);
        java.setSourceCode("class Main { public static void main(String[] args) {} }");
        return List.of(cpp, java);
    }

    private ProblemMetadataVO materializedMetadata() {
        ProblemMetadataVO metadata = new ProblemMetadataVO();
        metadata.setDifficulty(ProblemDifficulty.EASY);
        metadata.setTags(List.of());
        return metadata;
    }

    private ProblemAdminVO draftView() {
        return draftView(PROBLEM_KEY);
    }

    private ProblemAdminVO draftView(String problemKey) {
        ProblemAdminVO problem = new ProblemAdminVO();
        problem.setId(problemKey);
        problem.setArchived(false);
        problem.setPublicationStatus(ProblemPublicationStatus.DRAFT.name());
        return problem;
    }

    private AiProblemGenerationAgentClient.GeneratedPackage generatedPackage() {
        ObjectNode problem = objectMapper.createObjectNode();
        problem.put("problemKey", "generated-sum");
        problem.put("title", "Generated Sum");
        problem.put("statementFormat", "MARKDOWN");
        problem.put("statementContent", "Given two integers, output their sum.");
        problem.put("description", "Add two integers.");
        problem.put("inputDescription", "Two integers a and b.");
        problem.put("outputDescription", "Print a + b.");
        problem.put("constraints", "-1000 <= a, b <= 1000");
        problem.put("sampleInput", "1 2\n");
        problem.put("sampleOutput", "3\n");
        problem.put("timeLimitMs", 1000);
        problem.put("memoryLimitMb", 256);
        problem.putArray("supportedLanguages").add("CPP17").add("JAVA21");

        List<AiProblemGenerationAgentClient.GeneratedSample> samples = List.of(
                new AiProblemGenerationAgentClient.GeneratedSample("1 2\n", "3\n"),
                new AiProblemGenerationAgentClient.GeneratedSample("4 5\n", "9\n")
        );
        ObjectNode solutionPlan = objectMapper.createObjectNode();
        solutionPlan.put("complexity", "O(1)");
        List<AiProblemGenerationAgentClient.GeneratedSolution> solutions = List.of(
                new AiProblemGenerationAgentClient.GeneratedSolution(
                        "CPP17",
                        "PRIMARY",
                        "#include <iostream>\nint main(){long long a,b;std::cin>>a>>b;std::cout<<a+b<<'\\n';}",
                        "Direct addition"
                ),
                new AiProblemGenerationAgentClient.GeneratedSolution(
                        "JAVA21",
                        "INDEPENDENT",
                        "class Main { public static void main(String[] args) {} }",
                        "Independent implementation"
                )
        );
        List<AiProblemGenerationAgentClient.GeneratedTestCase> testCases = List.of(
                new AiProblemGenerationAgentClient.GeneratedTestCase("BOUNDARY", "-1000 1000\n", "Opposite extremes"),
                new AiProblemGenerationAgentClient.GeneratedTestCase("NORMAL", "123 456\n", "Ordinary values")
        );
        ObjectNode review = objectMapper.createObjectNode();
        review.put("approved", true);
        return new AiProblemGenerationAgentClient.GeneratedPackage(
                problem,
                samples,
                null,
                solutionPlan,
                List.of(),
                new AiProblemGenerationAgentClient.GeneratedValidator(
                        "CPP17",
                        "#include <iostream>\nint main(){long long a,b;return (std::cin>>a>>b)?0:1;}",
                        "Checks two integers"
                ),
                solutions,
                testCases,
                review,
                null
        );
    }

    private SandboxExecutionService.Compilation successfulCompilation() {
        return new SandboxExecutionService.Compilation(
                true,
                new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/work"),
                "",
                ""
        );
    }

    private SandboxExecutionService.RunResult successfulRun() {
        return new SandboxExecutionService.RunResult(
                false,
                false,
                false,
                0,
                0,
                1,
                1,
                "",
                "",
                true
        );
    }

    private String reviewPackageJson() {
        return """
                {
                  "problem": {
                    "title": "Generated Sum",
                    "statementContent": "Given two integers, output their sum.",
                    "description": "Add two integers.",
                    "inputDescription": "Two integers a and b.",
                    "outputDescription": "Print a + b.",
                    "constraints": "-1000 <= a, b <= 1000",
                    "samples": [
                      {"inputData": "1 2\\n", "outputData": "3\\n"},
                      {"inputData": "4 5\\n", "outputData": "9\\n"}
                    ]
                  },
                  "solutionPlan": {"complexity": "O(1)", "proof": "Proof"},
                  "solutions": [
                    {"role": "PRIMARY", "sourceCode": "SECRET_PRIMARY_SOURCE"},
                    {"role": "INDEPENDENT", "sourceCode": "SECRET_INDEPENDENT_SOURCE"}
                  ],
                  "validator": {"sourceCode": "SECRET_VALIDATOR_SOURCE"},
                  "testCases": [
                    {"inputData": "SECRET_HIDDEN_INPUT"}
                  ]
                }
                """;
    }
}
