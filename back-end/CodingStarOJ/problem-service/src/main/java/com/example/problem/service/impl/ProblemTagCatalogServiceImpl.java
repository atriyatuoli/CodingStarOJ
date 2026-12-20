package com.example.problem.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.KnowledgeTagEntity;
import com.example.pojo.vo.ProblemTagVO;
import com.example.problem.mapper.KnowledgeTagMapper;
import com.example.problem.service.ProblemTagCatalogService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class ProblemTagCatalogServiceImpl implements ProblemTagCatalogService {
    private static final int MAX_TAG_COUNT = 32;

    private final KnowledgeTagMapper knowledgeTagMapper;

    @Override
    public List<KnowledgeTagEntity> listActive() {
        return knowledgeTagMapper.selectList(Wrappers.<KnowledgeTagEntity>lambdaQuery()
                .eq(KnowledgeTagEntity::getActive, true)
                .orderByAsc(KnowledgeTagEntity::getCategory)
                .orderByAsc(KnowledgeTagEntity::getDisplayName));
    }

    @Override
    public List<KnowledgeTagEntity> resolveActive(Collection<String> tagCodes) {
        List<String> normalizedCodes = normalizeCodes(tagCodes);
        if (normalizedCodes.isEmpty()) return List.of();
        // Serialize new problem and generation references with teacher deactivation.
        boolean writing = TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly();
        List<KnowledgeTagEntity> candidates = writing
                ? knowledgeTagMapper.selectList(Wrappers.<KnowledgeTagEntity>lambdaQuery()
                        .in(KnowledgeTagEntity::getCode, normalizedCodes)
                        .orderByAsc(KnowledgeTagEntity::getCode).last("FOR UPDATE"))
                : knowledgeTagMapper.selectBatchIds(normalizedCodes);
        List<KnowledgeTagEntity> found = candidates.stream()
                .filter(tag -> Boolean.TRUE.equals(tag.getActive()))
                .toList();
        Map<String, KnowledgeTagEntity> byCode = new LinkedHashMap<>();
        for (KnowledgeTagEntity tag : found) byCode.put(tag.getCode(), tag);
        if (byCode.size() != normalizedCodes.size()) {
            Set<String> missing = new LinkedHashSet<>(normalizedCodes);
            missing.removeAll(byCode.keySet());
            throw new BusinessException(400, "Unknown or inactive problem tag: " + String.join(", ", missing));
        }
        return normalizedCodes.stream().map(byCode::get).toList();
    }

    @Override
    public List<KnowledgeTagEntity> findByCodes(Collection<String> tagCodes) {
        List<String> normalizedCodes = normalizeCodesWithoutLimit(tagCodes);
        if (normalizedCodes.isEmpty()) return List.of();
        return knowledgeTagMapper.selectBatchIds(normalizedCodes);
    }

    @Override
    public List<ProblemTagVO> toViews(Collection<KnowledgeTagEntity> tags) {
        if (tags == null || tags.isEmpty()) return List.of();
        return tags.stream().filter(Objects::nonNull).map(tag -> {
            ProblemTagVO view = new ProblemTagVO();
            view.setCode(tag.getCode());
            view.setCategory(tag.getCategory());
            view.setDisplayName(tag.getDisplayName());
            return view;
        }).toList();
    }

    private List<String> normalizeCodes(Collection<String> tagCodes) {
        List<String> normalized = normalizeCodesWithoutLimit(tagCodes);
        if (normalized.size() > MAX_TAG_COUNT) {
            throw new BusinessException(400, "At most " + MAX_TAG_COUNT + " problem tags are allowed");
        }
        return normalized;
    }

    private List<String> normalizeCodesWithoutLimit(Collection<String> tagCodes) {
        if (tagCodes == null || tagCodes.isEmpty()) return List.of();
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String value : tagCodes) {
            if (value == null || value.isBlank()) {
                throw new BusinessException(400, "Problem tag code cannot be blank");
            }
            String code = value.trim().toUpperCase(Locale.ROOT);
            if (!code.matches("[A-Z0-9_\\-]{2,64}")) {
                throw new BusinessException(400, "Invalid problem tag code: " + value.trim());
            }
            normalized.add(code);
        }
        return new ArrayList<>(normalized);
    }
}

