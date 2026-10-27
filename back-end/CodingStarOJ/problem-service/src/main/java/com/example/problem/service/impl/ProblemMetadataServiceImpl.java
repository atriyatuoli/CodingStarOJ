package com.example.problem.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.dto.ProblemMetadataDTO;
import com.example.pojo.entity.KnowledgeTagEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemTagEntity;
import com.example.pojo.enums.ProblemDifficulty;
import com.example.pojo.vo.ProblemAdminVO;
import com.example.pojo.vo.ProblemMetadataVO;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemTagMapper;
import com.example.problem.service.ProblemMetadataService;
import com.example.problem.service.ProblemService;
import com.example.problem.service.ProblemTagCatalogService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ProblemMetadataServiceImpl implements ProblemMetadataService {
    private final ProblemMapper problemMapper;
    private final ProblemTagMapper problemTagMapper;
    private final ProblemTagCatalogService tagCatalogService;
    private final ProblemService problemService;

    @Override
    public ProblemMetadataVO getMetadata(String problemKey) {
        ProblemEntity problem = problemService.getProblemEntityIncludingArchived(problemKey);
        return getMetadata(problem.getId());
    }

    @Override
    public ProblemMetadataVO getMetadata(Long problemId) {
        if (problemId == null) throw new BusinessException(404, "Problem not found");
        List<ProblemTagEntity> relations = problemTagMapper.selectList(Wrappers.<ProblemTagEntity>lambdaQuery()
                .eq(ProblemTagEntity::getProblemId, problemId));
        List<String> codes = relations.stream().map(ProblemTagEntity::getTagCode).toList();
        List<KnowledgeTagEntity> tags = tagCatalogService.findByCodes(codes);
        ProblemEntity problem = problemMapper.selectById(problemId);
        if (problem == null) throw new BusinessException(404, "Problem not found");
        ProblemMetadataVO result = new ProblemMetadataVO();
        result.setDifficulty(parseDifficulty(problem.getDifficulty()));
        result.setTags(tagCatalogService.toViews(tags));
        return result;
    }

    @Transactional
    @Override
    public ProblemMetadataVO updateMetadata(String problemKey, ProblemMetadataDTO request) {
        ProblemEntity problem = problemService.getProblemEntityIncludingArchived(problemKey);
        problemMapper.lockById(problem.getId());
        problem = problemService.getProblemEntityIncludingArchived(problemKey);
        if (request == null) throw new BusinessException(400, "request body is required");

if (Boolean.TRUE.equals(problem.getArchived())) {
            throw new BusinessException(403, "Archived problems are read-only");
        }
        ProblemDifficulty difficulty = parseDifficulty(request == null ? null : request.getDifficulty());
        List<KnowledgeTagEntity> tags = tagCatalogService.resolveActive(request == null ? null : request.getTagCodes());
        LocalDateTime now = LocalDateTime.now();
        problem.setDifficulty(difficulty.name());
        problem.setUpdatedAt(now);
        problemMapper.updateById(problem);
        problemTagMapper.delete(Wrappers.<ProblemTagEntity>lambdaQuery().eq(ProblemTagEntity::getProblemId, problem.getId()));
        for (KnowledgeTagEntity tag : tags) {
            ProblemTagEntity relation = new ProblemTagEntity();
            relation.setProblemId(problem.getId());
            relation.setTagCode(tag.getCode());
            relation.setCreatedAt(now);
            problemTagMapper.insert(relation);
        }
        return getMetadata(problem.getId());
    }

    @Override
    public void applyTo(String problemKey, ProblemAdminVO target) {
        if (target == null) return;
        ProblemMetadataVO metadata = getMetadata(problemKey);
        target.setDifficulty(metadata.getDifficulty());
        target.setTags(metadata.getTags());
    }

    @Override
    public void applyTo(Long problemId, ProblemAdminVO target) {
        if (target == null) return;
        ProblemMetadataVO metadata = getMetadata(problemId);
        target.setDifficulty(metadata.getDifficulty());
        target.setTags(metadata.getTags());
    }

    private ProblemDifficulty parseDifficulty(String value) {
        ProblemDifficulty difficulty = ProblemDifficulty.from(value);
        if (difficulty == null) throw new BusinessException(400, "Invalid problem difficulty");
        return difficulty;
    }
}

