package com.example.problem.domain;

import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemCatalogDirectory;
import com.example.pojo.dto.ProblemPageViewerDTO;
import com.example.pojo.vo.ProblemCatalogEntryVO;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.pojo.vo.ProblemReadinessVO;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.service.ProblemMetadataService;
import com.example.problem.service.ProblemPersonalStateService;
import com.example.problem.service.ProblemService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.List;

@Service
@RequiredArgsConstructor
public class LocalProblemCatalogDirectory implements ProblemCatalogDirectory {
    private final LocalProblemEvaluationDirectory evaluations;
    private final ProblemMapper problems;
    private final ProblemService problemService;
    private final ProblemMetadataService metadata;
    private final ProblemPersonalStateService personal;

    @Override
    public ProblemReadinessVO readiness(String problemKey) {
        return evaluations.readiness(problemKey);
    }

    @Override
    public ProblemReadinessVO readinessById(Long problemId) {
        return evaluations.readinessById(problemId);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public ProblemReadinessVO checkForPublication(Long problemId) {
        // Preserve the existing local parent-lock invariant until the reservation protocol lands.
        return evaluations.checkForPublication(problemId);
    }

    @Override
    public List<ProblemCatalogEntryVO> summaries(Collection<Long> problemIds) {
        if (problemIds == null || problemIds.size() > BATCH_SIZE
                || problemIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(400, "INVALID_PROBLEM_IDS");
        }
        if (problemIds.isEmpty()) return List.of();
        return problems.selectByIds(problemIds).stream()
                .map(row -> new ProblemCatalogEntryVO(row.getId(), row.getProblemKey(), row.getTitle())).toList();
    }

    @Override
    public ProblemDetailVO contestPage(String problemKey, ProblemPageViewerDTO viewer) {
        var facts = evaluations.getFacts(problemKey);
        if (!viewer.teacher() && (facts.archived() || !"PUBLISHED".equals(facts.publicationStatus())
                || !facts.referenceSolutionReady())) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        // The base reader has no contest/public-visibility callback. Copy the cached view before
        // applying viewer-specific state, so one browser's favorites never contaminate another.
        ProblemDetailVO view = new ProblemDetailVO();
        BeanUtils.copyProperties(problemService.getProblemDetail(problemKey), view);
        view.setArchived(facts.archived());
        view.setPublicationStatus(facts.publicationStatus());
        view.setReferenceReady(facts.referenceSolutionReady());
        var labels = metadata.getMetadata(problemKey);
        view.setDifficulty(labels.getDifficulty());
        view.setTags(labels.getTags());
        var state = personal.statusForViewer(facts.problemId(), viewer.userId());
        view.setPersonalStateAvailable(state.getPersonalStateAvailable());
        view.setFavorite(state.getFavorite());
        view.setSolved(state.getSolved());
        return view;
    }
}
