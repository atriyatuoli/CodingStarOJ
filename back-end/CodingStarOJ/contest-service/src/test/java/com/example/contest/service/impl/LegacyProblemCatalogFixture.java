package com.example.contest.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemCatalogDirectory;
import com.example.pojo.dto.ProblemPageViewerDTO;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.vo.ProblemCatalogEntryVO;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.pojo.vo.ProblemFactsVO;
import com.example.pojo.vo.ProblemReadinessVO;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.service.ProblemQueryService;
import com.example.problem.service.ProblemService;

import java.util.Collection;
import java.util.List;

/** Adapts existing literal mapper fixtures to the new domain seam, preserving their assertions. */
public record LegacyProblemCatalogFixture(ProblemMapper problems, ProblemSolutionMapper solutions,
                                         ProblemService service, ProblemQueryService queries)
        implements ProblemCatalogDirectory {
    @Override
    public ProblemReadinessVO readiness(String key) {
        ProblemEntity row = problems.selectOne(Wrappers.<ProblemEntity>lambdaQuery().eq(ProblemEntity::getProblemKey, key));
        if (row == null) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        return ready(row, solutions.selectCount(Wrappers.<ProblemSolutionEntity>lambdaQuery()
                .eq(ProblemSolutionEntity::getProblemId, row.getId()).eq(ProblemSolutionEntity::getActive, true)) > 0, false);
    }

    @Override
    public ProblemReadinessVO readinessById(Long id) {
        ProblemEntity row = problems.selectById(id);
        if (row == null) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        return ready(row, service.hasActiveReferenceSolution(id), service.listTestCases(id).stream()
                .anyMatch(item -> !Boolean.TRUE.equals(item.getSample())));
    }

    private ProblemReadinessVO ready(ProblemEntity row, boolean reference, boolean hidden) {
        return new ProblemReadinessVO(new ProblemFactsVO(row.getId(), row.getProblemKey(),
                Boolean.TRUE.equals(row.getArchived()), row.getPublicationStatus(), List.of(Language.CPP17), reference), hidden);
    }

    @Override
    public ProblemReadinessVO checkForPublication(Long id) {
        return readinessById(id);
    }

    @Override
    public List<ProblemCatalogEntryVO> summaries(Collection<Long> ids) {
        return ids.stream().map(problems::selectById).filter(java.util.Objects::nonNull)
                .map(row -> new ProblemCatalogEntryVO(row.getId(), row.getProblemKey(), row.getTitle() == null ? "" : row.getTitle())).toList();
    }

    @Override
    public ProblemDetailVO contestPage(String key, ProblemPageViewerDTO viewer) {
        return queries.getDetailForContest(key);
    }
}
