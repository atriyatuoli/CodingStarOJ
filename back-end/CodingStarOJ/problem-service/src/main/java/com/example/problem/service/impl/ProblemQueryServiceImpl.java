package com.example.problem.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.dto.ProblemListQuery;
import com.example.pojo.entity.KnowledgeTagEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemTagEntity;
import com.example.pojo.enums.ProblemDifficulty;
import com.example.pojo.enums.ProblemPublicationStatus;
import com.example.pojo.vo.ProblemAdminVO;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.pojo.vo.ProblemPersonalStatusVO;
import com.example.pojo.vo.ProblemSummaryVO;
import com.example.pojo.vo.ProblemTagVO;
import com.example.pojo.vo.ProblemAdminSummaryVO;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemTagMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemMetadataService;
import com.example.problem.service.ProblemPersonalStateService;
import com.example.problem.service.ProblemQueryService;
import com.example.problem.service.ProblemService;
import com.example.problem.service.ProblemTagCatalogService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class ProblemQueryServiceImpl implements ProblemQueryService {
    private final ProblemService problemService;
    private final ProblemMapper problemMapper;
    private final ProblemTagMapper problemTagMapper;
    private final ProblemTagCatalogService tagCatalogService;
    private final ProblemPersonalStateService personalStateService;
    private final ProblemMetadataService metadataService;
    private final ContestVisibilityService contestVisibilityService;

    @Override
    public List<ProblemSummaryVO> list(ProblemListQuery query) {
        ProblemListQuery safeQuery = query == null ? ProblemListQuery.empty() : query;
        if (safeQuery.favoriteOnly() || safeQuery.solvedOnly()) {
            personalStateService.requireAuthenticatedForFilter();
        }
        String keyword = safeQuery.keyword() == null ? null : safeQuery.keyword().trim();
        List<ProblemSummaryVO> base = problemService.listProblems(keyword, safeQuery.difficulty());
        if (base.isEmpty()) return base;
        Map<String, ProblemEntity> entities = problemMapper.selectList(Wrappers.<ProblemEntity>lambdaQuery()
                        .select(ProblemEntity::getId, ProblemEntity::getProblemKey, ProblemEntity::getDifficulty)
                        .in(ProblemEntity::getProblemKey, base.stream().map(ProblemSummaryVO::getId).toList()))
                .stream().collect(Collectors.toMap(ProblemEntity::getProblemKey, item -> item));
        List<Long> ids = entities.values().stream().map(ProblemEntity::getId).filter(Objects::nonNull).toList();
        Map<Long, List<ProblemTagVO>> tagsByProblem = loadTags(ids);
        Map<Long, ProblemPersonalStatusVO> statusByProblem = personalStateService.batchStatus(ids);
        Set<String> requestedTags = tagCatalogService.resolveActive(safeQuery.tagCodes()).stream()
                .map(KnowledgeTagEntity::getCode)
                .collect(Collectors.toSet());

        return base.stream().map(problem -> {
                    ProblemEntity entity = entities.get(problem.getId());
                    if (entity != null) {
                        problem.setDifficulty(parseDifficulty(entity.getDifficulty()));
                        problem.setTags(tagsByProblem.getOrDefault(entity.getId(), List.of()));
                        ProblemPersonalStatusVO status = statusByProblem.get(entity.getId());
                        applyStatus(problem, status);
                    } else {
                        problem.setDifficulty(ProblemDifficulty.UNSET);
                        problem.setTags(List.of());
                        applyStatus(problem, null);
                    }
                    return problem;
                })
                .filter(problem -> requestedTags.isEmpty() || problem.getTags().stream().map(ProblemTagVO::getCode).collect(Collectors.toSet()).containsAll(requestedTags))
                .filter(problem -> !safeQuery.favoriteOnly() || Boolean.TRUE.equals(problem.getFavorite()))
                .filter(problem -> !safeQuery.solvedOnly() || Boolean.TRUE.equals(problem.getSolved()))
                .toList();
    }

    @Override
    public ProblemDetailVO getDetail(String problemKey) {
        ProblemDetailVO problem = loadDetail(problemKey);
        applyStatus(problem, personalStateService.statusIfAuthenticated(problemKey));
        return problem;
    }

    @Override
    public ProblemDetailVO getDetailForContest(String problemKey) {
        ProblemDetailVO problem = loadDetail(problemKey);
        // The contest endpoint already authorizes this problem. Personal state must not
        // apply the public-library hiding rule a second time to registered participants.
        applyStatus(problem, personalStateService.statusForContest(problemKey));
        return problem;
    }

    private ProblemDetailVO loadDetail(String problemKey) {
        ProblemDetailVO problem = problemService.getProblemDetail(problemKey);
        ProblemMetadataVOAdapter.apply(metadataService.getMetadata(problemKey), problem);
        return problem;
    }

    @Override
    public void enrichAdminSummaries(List<ProblemAdminSummaryVO> problems) {
        if (problems.isEmpty()) return;
        var ids = problems.stream().map(ProblemAdminSummaryVO::getDomainId).toList();
        var tags = loadTags(ids);
        var difficulties = problemMapper.selectList(Wrappers.<ProblemEntity>lambdaQuery()
                        .select(ProblemEntity::getId, ProblemEntity::getDifficulty).in(ProblemEntity::getId, ids))
                .stream().collect(Collectors.toMap(ProblemEntity::getId, row -> parseDifficulty(row.getDifficulty())));
        for (var problem : problems) {
            problem.setDifficulty(difficulties.getOrDefault(problem.getDomainId(), ProblemDifficulty.UNSET));
            problem.setTags(tags.getOrDefault(problem.getDomainId(), List.of()));
            applyStatus(problem, null);
        }
        applyAdminContestVisibility(problems);
    }

    private void applyAdminContestVisibility(List<ProblemAdminSummaryVO> problems) {
        var eligible = problems.stream()
                .filter(problem -> !Boolean.TRUE.equals(problem.getArchived()))
                .filter(problem -> ProblemPublicationStatus.PUBLISHED.name().equals(problem.getPublicationStatus()))
                .filter(problem -> Boolean.TRUE.equals(problem.getReferenceReady()))
                .toList();
        if (eligible.isEmpty()) return;
        try {
            var hidden = contestVisibilityService.hiddenProblemIds(
                    eligible.stream().map(ProblemAdminSummaryVO::getDomainId).toList());
            eligible.forEach(problem -> problem.setHiddenByContest(hidden.contains(problem.getDomainId())));
        } catch (BusinessException unavailable) {
            if (unavailable.getCode() != 503) throw unavailable;
            log.warn("Contest visibility unavailable for the problem management list: {}", unavailable.getMessage());
            eligible.forEach(problem -> problem.setHiddenByContest(null));
        }
    }

    @Override
    public void enrichAdmin(ProblemAdminVO problem) {
        if (problem == null || problem.getId() == null) return;
        metadataService.applyTo(problem.getId(), problem);
        problem.setPersonalStateAvailable(false);
        problem.setFavorite(false);
        problem.setSolved(false);
    }

    private Map<Long, List<ProblemTagVO>> loadTags(List<Long> problemIds) {
        if (problemIds.isEmpty()) return Map.of();
        List<ProblemTagEntity> relations = problemTagMapper.selectList(Wrappers.<ProblemTagEntity>lambdaQuery()
                .in(ProblemTagEntity::getProblemId, problemIds));
        List<String> codes = relations.stream().map(ProblemTagEntity::getTagCode).distinct().toList();
        Map<String, KnowledgeTagEntity> catalog = tagCatalogService.findByCodes(codes).stream()
                .collect(Collectors.toMap(KnowledgeTagEntity::getCode, item -> item, (left, right) -> left));
        Map<Long, List<ProblemTagVO>> result = new LinkedHashMap<>();
        for (ProblemTagEntity relation : relations) {
            KnowledgeTagEntity tag = catalog.get(relation.getTagCode());
            if (tag == null) continue;
            ProblemTagVO view = tagCatalogService.toViews(List.of(tag)).get(0);
            result.computeIfAbsent(relation.getProblemId(), ignored -> new ArrayList<>()).add(view);
        }
        result.values().forEach(items -> items.sort(Comparator.comparing(ProblemTagVO::getCategory).thenComparing(ProblemTagVO::getDisplayName)));
        return result;
    }

    private void applyStatus(ProblemSummaryVO problem, ProblemPersonalStatusVO status) {
        if (status == null) {
            problem.setPersonalStateAvailable(false);
            problem.setFavorite(false);
            problem.setSolved(false);
        } else {
            problem.setPersonalStateAvailable(status.getPersonalStateAvailable());
            problem.setFavorite(status.getFavorite());
            problem.setSolved(status.getSolved());
        }
    }

    private void applyStatus(ProblemDetailVO problem, ProblemPersonalStatusVO status) {
        if (status == null) {
            problem.setPersonalStateAvailable(false);
            problem.setFavorite(false);
            problem.setSolved(false);
        } else {
            problem.setPersonalStateAvailable(status.getPersonalStateAvailable());
            problem.setFavorite(status.getFavorite());
            problem.setSolved(status.getSolved());
        }
    }

    private ProblemDifficulty parseDifficulty(String value) {
        ProblemDifficulty result = ProblemDifficulty.from(value);
        return result == null ? ProblemDifficulty.UNSET : result;
    }

    private static final class ProblemMetadataVOAdapter {
        private static void apply(com.example.pojo.vo.ProblemMetadataVO metadata, ProblemDetailVO target) {
            target.setDifficulty(metadata.getDifficulty());
            target.setTags(metadata.getTags());
        }
    }
}

