package com.example.problem.service;

import com.example.pojo.dto.CreateAiTestGenerationDTO;
import com.example.pojo.dto.PromoteAiTestInputDTO;
import com.example.pojo.dto.SaveAiTestInputDraftDTO;
import com.example.pojo.vo.AiTestGenerationVO;
import com.example.pojo.vo.CreateAiTestGenerationVO;
import com.example.pojo.vo.PromoteAiTestInputVO;
import com.example.pojo.vo.SaveAiTestInputDraftVO;

public interface AiTestGenerationService {
    CreateAiTestGenerationVO create(
            String problemKey,
            CreateAiTestGenerationDTO request,
            String idempotencyKey
    );

    AiTestGenerationVO get(String generationId);
    CreateAiTestGenerationVO retry(String generationId, com.example.pojo.dto.RetryAiTaskDTO request, String idempotencyKey);

    SaveAiTestInputDraftVO saveDraft(String generationId, SaveAiTestInputDraftDTO request);

    PromoteAiTestInputVO promote(String generationId, PromoteAiTestInputDTO request);
}
