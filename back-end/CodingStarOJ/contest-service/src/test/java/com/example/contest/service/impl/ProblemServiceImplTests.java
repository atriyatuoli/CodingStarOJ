package com.example.contest.service.impl;

import com.example.problem.service.impl.ProblemServiceImpl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.exception.BusinessException;
import com.example.pojo.dto.SaveProblemDTO;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.ProblemDifficulty;
import com.example.pojo.enums.ProblemPublicationStatus;
import com.example.pojo.enums.ProblemStatementFormat;
import com.example.pojo.vo.ProblemAdminVO;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.TestCaseIndexAllocator;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProblemServiceImplTests {
    private ProblemMapper problemMapper;
    private TestCaseMapper testCaseMapper;
    private TestCaseIndexAllocator testCaseIndexAllocator;
    private ProblemSolutionMapper solutionMapper;
    private ContestVisibilityService contestVisibilityService;
    private ProblemServiceImpl service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ProblemEntity.class
        );
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ProblemSolutionEntity.class
        );
        problemMapper = mock(ProblemMapper.class);
        testCaseMapper = mock(TestCaseMapper.class);
        testCaseIndexAllocator = mock(TestCaseIndexAllocator.class);
        solutionMapper = mock(ProblemSolutionMapper.class);
        contestVisibilityService = mock(ContestVisibilityService.class);
        service = new ProblemServiceImpl(
                problemMapper, testCaseMapper, testCaseIndexAllocator, solutionMapper, contestVisibilityService
        );
    }

    @Test
    void problemDetailIncludesEffectiveLimitsOnlyForEnabledLanguages() {
        ProblemEntity problem = publishedProblem(7L, "sum");
        problem.setSupportedLanguages("CPP17,PYTHON3");
        when(problemMapper.selectOne(any())).thenReturn(problem);
        var detail = service.getProblemDetail("sum");
        assertThat(detail.getLanguageLimits()).containsOnlyKeys(Language.CPP17, Language.PYTHON3);
        assertThat(detail.getLanguageLimits().get(Language.CPP17).timeLimitMs()).isEqualTo(1000);
        assertThat(detail.getLanguageLimits().get(Language.PYTHON3).timeLimitMs()).isEqualTo(2000);
        assertThat(detail.getLanguageLimits().get(Language.PYTHON3).memoryLimitMb()).isEqualTo(512);
    }

    @Test
    void createPersistsPublishedProblemAndItsSampleCaseTogether() {
        doAnswer(invocation -> {
            ProblemEntity problem = invocation.getArgument(0);
            problem.setId(42L);
            return 1;
        }).when(problemMapper).insert(any(ProblemEntity.class));

        ProblemAdminVO result = service.createProblem(validRequest(null));

        ArgumentCaptor<ProblemEntity> problem = ArgumentCaptor.forClass(ProblemEntity.class);
        ArgumentCaptor<TestCaseEntity> sample = ArgumentCaptor.forClass(TestCaseEntity.class);
        verify(problemMapper).insert(problem.capture());
        verify(testCaseMapper).insert(sample.capture());
        assertThat(problem.getValue().getProblemKey()).isEqualTo("P00042");
        assertThat(problem.getValue().getArchived()).isFalse();
        assertThat(problem.getValue().getPublicationStatus()).isEqualTo(ProblemPublicationStatus.PUBLISHED.name());
        assertThat(problem.getValue().getNextCaseIndex()).isEqualTo(2);
        assertThat(sample.getValue().getProblemId()).isEqualTo(42L);
        assertThat(sample.getValue().getCaseIndex()).isEqualTo(1);
        assertThat(sample.getValue().getSample()).isTrue();
        assertThat(sample.getValue().getInputData()).isEqualTo("1 2\n");
        assertThat(result.getId()).isEqualTo("P00042");
        assertThat(result.getArchived()).isFalse();
        assertThat(result.getPublicationStatus()).isEqualTo(ProblemPublicationStatus.PUBLISHED.name());
        assertThat(result.getReferenceReady()).isFalse();
    }

    @Test
    void createProblemDraftPersistsDraftPublicationStatusAndSampleCase() {
        doAnswer(invocation -> {
            ProblemEntity problem = invocation.getArgument(0);
            problem.setId(44L);
            return 1;
        }).when(problemMapper).insert(any(ProblemEntity.class));

        ProblemAdminVO result = service.createProblemDraft(validRequest(null));

        ArgumentCaptor<ProblemEntity> problem = ArgumentCaptor.forClass(ProblemEntity.class);
        ArgumentCaptor<TestCaseEntity> sample = ArgumentCaptor.forClass(TestCaseEntity.class);
        verify(problemMapper).insert(problem.capture());
        verify(testCaseMapper).insert(sample.capture());
        assertThat(problem.getValue().getArchived()).isFalse();
        assertThat(problem.getValue().getPublicationStatus()).isEqualTo(ProblemPublicationStatus.DRAFT.name());
        assertThat(sample.getValue().getProblemId()).isEqualTo(44L);
        assertThat(sample.getValue().getSample()).isTrue();
        assertThat(result.getId()).isEqualTo("P00044");
        assertThat(result.getPublicationStatus()).isEqualTo(ProblemPublicationStatus.DRAFT.name());
        assertThat(result.getReferenceReady()).isFalse();
    }

    @Test
    void createPersistsMarkdownStatementSource() {
        doAnswer(invocation -> {
            ProblemEntity problem = invocation.getArgument(0);
            problem.setId(43L);
            return 1;
        }).when(problemMapper).insert(any(ProblemEntity.class));
        SaveProblemDTO request = validRequest(null);
        request.setStatementFormat(ProblemStatementFormat.MARKDOWN);
        request.setStatementContent("# Range Sum\n\nFor $1 \\le n \\le 10^5$, compute the answer.\n");

        ProblemAdminVO result = service.createProblem(request);

        ArgumentCaptor<ProblemEntity> problem = ArgumentCaptor.forClass(ProblemEntity.class);
        verify(problemMapper).insert(problem.capture());
        assertThat(problem.getValue().getStatementFormat()).isEqualTo("MARKDOWN");
        assertThat(problem.getValue().getStatementContent()).contains("$1 \\le n");
        assertThat(problem.getValue().getPublicationStatus()).isEqualTo(ProblemPublicationStatus.PUBLISHED.name());
        assertThat(result.getStatementFormat()).isEqualTo(ProblemStatementFormat.MARKDOWN);
        assertThat(result.getStatementContent()).startsWith("# Range Sum");
    }

    @Test
    void oversizedRichStatementIsRejectedBeforeAnyWrite() {
        SaveProblemDTO request = validRequest(null);
        request.setStatementFormat(ProblemStatementFormat.LATEX);
        request.setStatementContent("\u4e00".repeat(100_001));

        assertThatThrownBy(() -> service.createProblem(request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("statementContent is too long");
        verify(problemMapper, never()).insert(any(ProblemEntity.class));
        verify(testCaseMapper, never()).insert(any(TestCaseEntity.class));
    }

    @Test
    void updateSynchronizesThePublishedSampleWithTheJudgeCase() {
        ProblemEntity existing = publishedProblem(7L, "range-sum");
        TestCaseEntity sample = new TestCaseEntity();
        sample.setId(19L);
        sample.setProblemId(7L);
        sample.setCaseIndex(3);
        sample.setInputData("old input\n");
        sample.setExpectedOutput("old output\n");
        sample.setSample(true);
        when(problemMapper.lockByKey(existing.getProblemKey())).thenReturn(existing);
        when(problemMapper.lockById(7L)).thenReturn(7L);
        when(testCaseMapper.selectList(any())).thenReturn(List.of(sample));
        SaveProblemDTO request = validRequest("range-sum");
        request.setSampleInput("5 8\n");
        request.setSampleOutput("13\n");

        ProblemAdminVO result = service.updateProblem("range-sum", request);

        verify(problemMapper).updateById(existing);
        verify(testCaseMapper).updateById(sample);
        verify(solutionMapper).update(any(), any());
        assertThat(existing.getPublicationStatus()).isEqualTo(ProblemPublicationStatus.PUBLISHED.name());
        assertThat(sample.getInputData()).isEqualTo("5 8\n");
        assertThat(sample.getExpectedOutput()).isEqualTo("13\n");
        assertThat(result.getSampleOutput()).isEqualTo("13\n");
    }

    @Test
    void updateStatementTextKeepsTheActiveReferenceSolution() {
        ProblemEntity existing = publishedProblem(7L, "range-sum");
        when(problemMapper.lockByKey(existing.getProblemKey())).thenReturn(existing);
        when(problemMapper.lockById(7L)).thenReturn(7L);
        TestCaseEntity sample = new TestCaseEntity();
        sample.setId(70L);
        sample.setProblemId(7L);
        sample.setCaseIndex(1);
        sample.setInputData("1 2\\n");
        sample.setExpectedOutput("3\\n");
        sample.setSample(true);
        when(testCaseMapper.selectList(any())).thenReturn(List.of(sample));
        SaveProblemDTO request = validRequest("range-sum");
        request.setDescription("Reworded statement only.");

        service.updateProblem("range-sum", request);

        // 题面文字变化不属于判题契约，active 标程必须保留，referenceReady 不能掉。
        verify(solutionMapper, never()).update(any(), any());
    }

    @Test
    void publicListRequiresPublishedUnarchivedProblemWithActiveReferenceSolution() {
        ProblemEntity draftReady = draftProblem(7L, "draft-ready");
        ProblemEntity publishedWithoutReference = publishedProblem(8L, "published-without-reference");
        ProblemEntity publishedReady = publishedProblem(9L, "published-ready");
        ProblemEntity archivedReady = archivedProblem(10L, "archived-ready", ProblemPublicationStatus.PUBLISHED);
        when(solutionMapper.selectObjs(any())).thenReturn(List.of(7L, 9L, 10L));
        when(problemMapper.selectPublished(null, null)).thenReturn(List.of(
                draftReady,
                publishedWithoutReference,
                publishedReady,
                archivedReady
        ));

        var result = service.listProblems();

        assertThat(result).singleElement().satisfies(item -> {
            assertThat(item.getId()).isEqualTo("published-ready");
            assertThat(item.getReferenceReady()).isTrue();
        });
    }

    @Test
    void filteredPublicListDelegatesDynamicFiltersToTheMapper() {
        ProblemEntity problem = publishedProblem(15L, "range-sum");
        problem.setDifficulty(ProblemDifficulty.EASY.name());
        when(solutionMapper.selectObjs(any())).thenReturn(List.of(15L));
        when(problemMapper.selectPublished("SUM", ProblemDifficulty.EASY.name())).thenReturn(List.of(problem));

        var result = service.listProblems("  SUM  ", ProblemDifficulty.EASY);

        verify(problemMapper).selectPublished("SUM", ProblemDifficulty.EASY.name());
        assertThat(result).singleElement().satisfies(item -> {
            assertThat(item.getId()).isEqualTo("range-sum");
            assertThat(item.getReferenceReady()).isTrue();
        });
    }
    @Test
    void createAllowsAnEmptySampleInput() {
        doAnswer(invocation -> {
            ProblemEntity problem = invocation.getArgument(0);
            problem.setId(42L);
            return 1;
        }).when(problemMapper).insert(any(ProblemEntity.class));
        SaveProblemDTO request = validRequest(null);
        request.setSampleInput("");
        ArgumentCaptor<TestCaseEntity> sample = ArgumentCaptor.forClass(TestCaseEntity.class);

        service.createProblem(request);

        verify(testCaseMapper).insert(sample.capture());
        assertThat(sample.getValue().getInputData()).isEmpty();
        assertThat(sample.getValue().getExpectedOutput()).isEqualTo("3\n");
    }

    @Test
    void updateRejectsASampleInputThatDuplicatesAHiddenCase() {
        ProblemEntity existing = publishedProblem(7L, "range-sum");
        TestCaseEntity sample = new TestCaseEntity();
        sample.setId(1L);
        sample.setProblemId(7L);
        sample.setCaseIndex(1);
        sample.setInputData("1 2\n");
        sample.setExpectedOutput("3\n");
        sample.setSample(true);
        TestCaseEntity hidden = new TestCaseEntity();
        hidden.setId(2L);
        hidden.setProblemId(7L);
        hidden.setCaseIndex(2);
        hidden.setInputData("");
        hidden.setExpectedOutput("constant\n");
        hidden.setSample(false);
        when(problemMapper.lockByKey(existing.getProblemKey())).thenReturn(existing);
        when(problemMapper.lockById(7L)).thenReturn(7L);
        when(testCaseMapper.selectList(any())).thenReturn(List.of(sample, hidden));
        SaveProblemDTO request = validRequest("range-sum");
        request.setSampleInput("");

        assertThatThrownBy(() -> service.updateProblem("range-sum", request))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(solutionMapper, never()).update(any(), any());
    }

    @Test
    void archivedProblemIsExcludedFromPublicLookupButAvailableToTeachers() {
        ProblemEntity archived = archivedProblem(9L, "old-problem", ProblemPublicationStatus.PUBLISHED);
        when(problemMapper.selectOne(any())).thenReturn(null, archived);

        assertThatThrownBy(() -> service.getProblemEntity("old-problem"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
        ProblemAdminVO managed = service.getProblemForManagement("old-problem");
        assertThat(managed.getArchived()).isTrue();
        assertThat(managed.getPublicationStatus()).isEqualTo(ProblemPublicationStatus.PUBLISHED.name());
    }

    @Test
    void restoreUnarchivesDraftWithoutBypassingPublication() {
        ProblemEntity archivedDraft = archivedProblem(9L, "old-draft", ProblemPublicationStatus.DRAFT);
        when(problemMapper.selectOne(any())).thenReturn(archivedDraft);
        when(problemMapper.lockByKey("old-draft")).thenReturn(archivedDraft);

        ProblemAdminVO restored = service.restoreProblem("old-draft");

        verify(problemMapper).updateById(archivedDraft);
        assertThat(archivedDraft.getArchived()).isFalse();
        assertThat(archivedDraft.getPublicationStatus()).isEqualTo(ProblemPublicationStatus.DRAFT.name());
        assertThat(restored.getArchived()).isFalse();
        assertThat(restored.getPublicationStatus()).isEqualTo(ProblemPublicationStatus.DRAFT.name());
        assertThat(service.isPublished(archivedDraft)).isFalse();
    }

    @Test
    void publishProblemMovesDraftToPublishedAndThenBecomesIdempotent() {
        ProblemEntity draft = draftProblem(11L, "reviewed-problem");
        ProblemEntity published = publishedProblem(11L, "reviewed-problem");
        when(problemMapper.selectOne(any())).thenReturn(draft, draft, published);
        when(problemMapper.lockById(11L)).thenReturn(11L);
        when(problemMapper.update(isNull(), any())).thenReturn(1);

        assertThat(service.publishProblem("reviewed-problem")).isTrue();
        assertThat(service.publishProblem("reviewed-problem")).isTrue();

        verify(problemMapper, times(1)).lockById(11L);
        verify(problemMapper, times(1)).update(isNull(), any());
    }

    @Test
    void archivedProblemCannotBePublished() {
        ProblemEntity archivedDraft = archivedProblem(12L, "archived-draft", ProblemPublicationStatus.DRAFT);
        when(problemMapper.selectOne(any())).thenReturn(archivedDraft);

        assertThatThrownBy(() -> service.publishProblem("archived-draft"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(problemMapper, never()).lockById(any());
        verify(problemMapper, never()).update(any(), any());
    }

    @Test
    void publicationConflictIsRejectedWhenConditionalUpdateLosesRace() {
        ProblemEntity draft = draftProblem(13L, "racing-draft");
        when(problemMapper.selectOne(any())).thenReturn(draft);
        when(problemMapper.lockById(13L)).thenReturn(13L);
        when(problemMapper.update(isNull(), any())).thenReturn(0);

        assertThatThrownBy(() -> service.publishProblem("racing-draft"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("changed while publishing")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));
    }

    @Test
    void invalidProblemKeyIsRejectedBeforeAnyWrite() {
        SaveProblemDTO request = validRequest("Bad Key");

        assertThatThrownBy(() -> service.createProblem(request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("题目编号由系统分配");
        verify(problemMapper, never()).insert(any(ProblemEntity.class));
        verify(testCaseMapper, never()).insert(any(TestCaseEntity.class));
    }

    @Test
    void sampleLimitCountsUtf8Bytes() {
        SaveProblemDTO request = validRequest(null);
        request.setSampleInput("汉".repeat(349526));
        assertThatThrownBy(() -> service.createProblem(request)).isInstanceOf(BusinessException.class);
        verify(problemMapper, never()).insert(any(ProblemEntity.class));
    }

    private SaveProblemDTO validRequest(String problemKey) {
        SaveProblemDTO request = new SaveProblemDTO();
        request.setProblemKey(problemKey);
        request.setTitle("Range Sum");
        request.setDescription("Add two values.");
        request.setInputDescription("Two integers.");
        request.setOutputDescription("Their sum.");
        request.setSampleInput("1 2\n");
        request.setSampleOutput("3\n");
        request.setConstraints("Absolute values do not exceed 1e9.");
        request.setTimeLimitMs(1000L);
        request.setMemoryLimitMb(256L);
        request.setSupportedLanguages(List.of(Language.JAVA21, Language.CPP17));
        return request;
    }

    private ProblemEntity draftProblem(Long id, String problemKey) {
        return problem(id, problemKey, false, ProblemPublicationStatus.DRAFT);
    }

    private ProblemEntity publishedProblem(Long id, String problemKey) {
        return problem(id, problemKey, false, ProblemPublicationStatus.PUBLISHED);
    }

    private ProblemEntity archivedProblem(Long id, String problemKey, ProblemPublicationStatus publicationStatus) {
        return problem(id, problemKey, true, publicationStatus);
    }

    private ProblemEntity problem(
            Long id,
            String problemKey,
            boolean archived,
            ProblemPublicationStatus publicationStatus
    ) {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(id);
        problem.setProblemKey(problemKey);
        problem.setTitle("Range Sum");
        problem.setDescription("Add two values.");
        problem.setInputDescription("Two integers.");
        problem.setOutputDescription("Their sum.");
        problem.setSampleInput("1 2\n");
        problem.setSampleOutput("3\n");
        problem.setConstraintsText("Absolute values do not exceed 1e9.");
        problem.setTimeLimitMs(1000L);
        problem.setMemoryLimitMb(256L);
        problem.setSupportedLanguages("JAVA21,CPP17");
        problem.setArchived(archived);
        problem.setPublicationStatus(publicationStatus.name());
        problem.setCreatedAt(LocalDateTime.now().minusDays(1));
        problem.setUpdatedAt(LocalDateTime.now());
        return problem;
    }

}
