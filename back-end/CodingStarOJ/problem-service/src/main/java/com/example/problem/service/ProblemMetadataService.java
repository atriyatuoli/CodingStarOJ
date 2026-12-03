package com.example.problem.service;

import com.example.pojo.dto.ProblemMetadataDTO;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.vo.ProblemAdminVO;
import com.example.pojo.vo.ProblemMetadataVO;

public interface ProblemMetadataService {
    ProblemMetadataVO getMetadata(String problemKey);
    ProblemMetadataVO getMetadata(Long problemId);
    ProblemMetadataVO updateMetadata(String problemKey, ProblemMetadataDTO request);
    void applyTo(String problemKey, ProblemAdminVO target);
    void applyTo(Long problemId, ProblemAdminVO target);
}
