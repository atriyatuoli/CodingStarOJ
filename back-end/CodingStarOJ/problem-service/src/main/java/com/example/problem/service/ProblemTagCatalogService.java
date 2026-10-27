package com.example.problem.service;

import com.example.pojo.entity.KnowledgeTagEntity;
import com.example.pojo.vo.ProblemTagVO;

import java.util.Collection;
import java.util.List;

public interface ProblemTagCatalogService {
    List<KnowledgeTagEntity> listActive();
    List<KnowledgeTagEntity> resolveActive(Collection<String> tagCodes);
    List<KnowledgeTagEntity> findByCodes(Collection<String> tagCodes);
    List<ProblemTagVO> toViews(Collection<KnowledgeTagEntity> tags);
}
