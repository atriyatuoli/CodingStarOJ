package com.example.contest.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import com.example.problem.service.impl.ProblemMetadataServiceImpl;

import com.example.common.exception.BusinessException;
import com.example.pojo.dto.ProblemMetadataDTO;
import com.example.pojo.entity.KnowledgeTagEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemTagEntity;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemTagMapper;
import com.example.problem.service.ProblemService;
import com.example.problem.service.ProblemTagCatalogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProblemMetadataServiceImplTests {
    private ProblemMapper problemMapper;
    private ProblemTagMapper problemTagMapper;
    private ProblemTagCatalogService catalogService;
    private ProblemService problemService;
    private ProblemMetadataServiceImpl service;
    private ProblemEntity problem;
    private KnowledgeTagEntity dp;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ProblemEntity.class);
        problemMapper = mock(ProblemMapper.class);
        problemTagMapper = mock(ProblemTagMapper.class);
        catalogService = mock(ProblemTagCatalogService.class);
        problemService = mock(ProblemService.class);
        service = new ProblemMetadataServiceImpl(problemMapper, problemTagMapper, catalogService, problemService);
        problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("dp-basic");
        problem.setDifficulty("UNSET");
        problem.setArchived(false);
        dp = new KnowledgeTagEntity();
        dp.setCode("ALGORITHM_DP");
        dp.setCategory("ALGORITHM");
        dp.setDisplayName("动态规划");
        dp.setActive(true);
        when(problemService.lockCurrentProblem("dp-basic")).thenReturn(problem);
        when(problemMapper.selectById(7L)).thenReturn(problem);
        when(catalogService.resolveActive(any())).thenReturn(List.of(dp));
        when(catalogService.findByCodes(any())).thenReturn(List.of(dp));
        when(problemTagMapper.selectList(any())).thenReturn(List.of());
    }

    @Test
    void metadataUpdateCanSetDifficultyAndTagsAtomically() {
        ProblemMetadataDTO request = new ProblemMetadataDTO();
        request.setDifficulty("EASY");
        request.setTagCodes(List.of("ALGORITHM_DP"));
        ProblemEntity saved = new ProblemEntity();
        saved.setDifficulty("EASY");
        when(problemMapper.selectById(7L)).thenReturn(saved);

        var result = service.updateMetadata("dp-basic", request);

        assertThat(result.getDifficulty().name()).isEqualTo("EASY");
        verify(problemService).lockCurrentProblem("dp-basic");
        verify(problemTagMapper).delete(any());
        verify(problemTagMapper).insert(any(ProblemTagEntity.class));
    }

    @Test
    void emptyTagListClearsExistingTags() {
        ProblemMetadataDTO request = new ProblemMetadataDTO();
        request.setDifficulty("HARD");
        request.setTagCodes(List.of());
        when(catalogService.resolveActive(any())).thenReturn(List.of());

        var result = service.updateMetadata("dp-basic", request);

        assertThat(result.getTags()).isEmpty();
        verify(problemTagMapper).delete(any());
    }

    @Test
    void archivedProblemCannotChangeMetadata() {
        problem.setArchived(true);
        ProblemMetadataDTO request = new ProblemMetadataDTO();
        request.setDifficulty("HARD");
        request.setTagCodes(List.of());

        assertThatThrownBy(() -> service.updateMetadata("dp-basic", request))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(403));
    }
}
