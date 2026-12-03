package com.example.contest.service.impl;

import com.example.problem.service.impl.ProblemTagCatalogServiceImpl;

import com.example.common.exception.BusinessException;
import com.example.pojo.entity.KnowledgeTagEntity;
import com.example.problem.mapper.KnowledgeTagMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProblemTagCatalogServiceImplTests {
    private KnowledgeTagMapper mapper;
    private ProblemTagCatalogServiceImpl service;

    @BeforeEach
    void setUp() {
        mapper = mock(KnowledgeTagMapper.class);
        service = new ProblemTagCatalogServiceImpl(mapper);
    }

    @Test
    void emptyTagListIsValid() {
        assertThat(service.resolveActive(List.of())).isEmpty();
    }

    @Test
    void duplicateCodesAreNormalizedBeforeValidation() {
        KnowledgeTagEntity tag = tag("ALGORITHM_DP", "ALGORITHM", "动态规划", true);
        when(mapper.selectBatchIds(any())).thenReturn(List.of(tag));

        assertThat(service.resolveActive(List.of(" algorithm_dp ", "ALGORITHM_DP")))
                .extracting(KnowledgeTagEntity::getCode)
                .containsExactly("ALGORITHM_DP");
    }

    @Test
    void unknownTagIsRejected() {
        when(mapper.selectBatchIds(any())).thenReturn(List.of());

        assertThatThrownBy(() -> service.resolveActive(List.of("FREE_NOTE")))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(400));
    }

    @Test
    void moreThanThirtyTwoTagsIsRejectedBeforeDatabaseLookup() {
        List<String> codes = java.util.stream.IntStream.range(0, 33).mapToObj(index -> "TAG_" + index).toList();

        assertThatThrownBy(() -> service.resolveActive(codes))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("At most 32");
    }

    private KnowledgeTagEntity tag(String code, String category, String displayName, boolean active) {
        KnowledgeTagEntity tag = new KnowledgeTagEntity();
        tag.setCode(code);
        tag.setCategory(category);
        tag.setDisplayName(displayName);
        tag.setActive(active);
        return tag;
    }
}
