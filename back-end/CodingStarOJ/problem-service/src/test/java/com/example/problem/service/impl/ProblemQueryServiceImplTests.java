package com.example.problem.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemTagEntity;
import com.example.pojo.vo.ProblemAdminSummaryVO;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemTagMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemTagCatalogService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProblemQueryServiceImplTests {
    @Mock private ProblemMapper problemMapper;
    @Mock private ProblemTagMapper problemTagMapper;
    @Mock private ProblemTagCatalogService tagCatalogService;
    @Mock private ContestVisibilityService contestVisibilityService;
    @InjectMocks private ProblemQueryServiceImpl service;

    @BeforeAll
    static void initializeMapperMetadata() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "problem-query-test");
        TableInfoHelper.initTableInfo(assistant, ProblemEntity.class);
        TableInfoHelper.initTableInfo(assistant, ProblemTagEntity.class);
    }

    @Test
    void publishedProblemsReflectCurrentContestVisibility() {
        ProblemAdminSummaryVO hidden = publishedProblem(1L, true);
        ProblemAdminSummaryVO visible = publishedProblem(5L, true);
        ProblemAdminSummaryVO notReady = publishedProblem(2L, false);
        when(contestVisibilityService.hiddenProblemIds(List.of(1L, 5L))).thenReturn(Set.of(1L), Set.of());
        when(tagCatalogService.findByCodes(any())).thenReturn(List.of());

        service.enrichAdminSummaries(List.of(hidden, visible, notReady));

        assertThat(List.of(hidden, visible, notReady)).extracting(ProblemAdminSummaryVO::getHiddenByContest)
                .containsExactly(true, false, null);

        service.enrichAdminSummaries(List.of(hidden, visible, notReady));

        assertThat(List.of(hidden, visible, notReady)).extracting(ProblemAdminSummaryVO::getHiddenByContest)
                .containsExactly(false, false, null);
    }

    @Test
    void contestOutageLeavesVisibilityUnknownAndPreservesManagementList() {
        ProblemAdminSummaryVO problem = publishedProblem(1L, true);
        when(contestVisibilityService.hiddenProblemIds(List.of(1L)))
                .thenThrow(new BusinessException(503, "CONTEST_FACTS_UNAVAILABLE"));
        when(tagCatalogService.findByCodes(any())).thenReturn(List.of());

        service.enrichAdminSummaries(List.of(problem));

        assertThat(problem.getHiddenByContest()).isNull();
        assertThat(problem.getTags()).isEmpty();
    }

    private ProblemAdminSummaryVO publishedProblem(long id, boolean referenceReady) {
        ProblemAdminSummaryVO problem = new ProblemAdminSummaryVO();
        problem.setDomainId(id);
        problem.setPublicationStatus("PUBLISHED");
        problem.setArchived(false);
        problem.setReferenceReady(referenceReady);
        return problem;
    }
}
