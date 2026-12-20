package com.example.problem.service;

import com.example.pojo.dto.CreateAiProblemGenerationDTO;
import com.example.pojo.dto.PublishAiProblemGenerationDTO;
import com.example.pojo.vo.AiProblemGenerationVO;
import com.example.pojo.vo.CreateAiProblemGenerationVO;
import com.example.pojo.vo.AiProblemGenerationPublicationVO;
import com.example.pojo.vo.AiProblemGenerationHealthVO;

public interface AiProblemGenerationService {
    record Summary(String generationId, String topicHint, String status, java.time.LocalDateTime createdAt) {}
    record TaskPage(java.util.List<Summary> items, boolean hasMore) {}
    TaskPage listMine(int page);
    String approvedInputValidator(Long problemId, String problemKey);
    AiProblemGenerationHealthVO health();
    AiProblemGenerationHealthVO probe();
    CreateAiProblemGenerationVO create(CreateAiProblemGenerationDTO request, String idempotencyKey);
    AiProblemGenerationVO get(String generationId);
    AiProblemGenerationVO reviewDetail(String generationId);
    CreateAiProblemGenerationVO approveDraft(String generationId, String version);
    CreateAiProblemGenerationVO retry(String generationId, com.example.pojo.dto.RetryAiTaskDTO request, String idempotencyKey);
    AiProblemGenerationPublicationVO publish(String generationId, PublishAiProblemGenerationDTO request, String idempotencyKey);
}
