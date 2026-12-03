package com.example.problem.controller;

import com.example.common.result.Result;
import com.example.pojo.dto.CreateAiTestGenerationDTO;
import com.example.pojo.dto.SaveAiTestInputDraftDTO;
import com.example.pojo.dto.PromoteAiTestInputDTO;
import com.example.pojo.vo.AiTestGenerationVO;
import com.example.pojo.vo.CreateAiTestGenerationVO;
import com.example.pojo.vo.SaveAiTestInputDraftVO;
import com.example.pojo.vo.PromoteAiTestInputVO;
import com.example.problem.service.AiTestGenerationService;
import com.example.pojo.enums.UserRole;
import com.example.common.web.auth.RequireRole;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequireRole(UserRole.TEACHER)
public class AiTestGenerationController {
    private final AiTestGenerationService generationService;

    @PostMapping("/api/problems/{problemId}/test-case-generations")
    public ResponseEntity<Result<CreateAiTestGenerationVO>> create(
            @PathVariable("problemId") String problemId,
            @RequestBody CreateAiTestGenerationDTO request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        return ResponseEntity.accepted().body(Result.success(generationService.create(problemId, request, idempotencyKey)));
    }

    @GetMapping("/api/test-case-generations/{generationId}")
    public Result<AiTestGenerationVO> get(@PathVariable("generationId") String generationId) {
        return Result.success(generationService.get(generationId));
    }

    @PostMapping("/api/test-case-generations/{generationId}/save-draft")
    public Result<SaveAiTestInputDraftVO> saveDraft(
            @PathVariable("generationId") String generationId,
            @RequestBody SaveAiTestInputDraftDTO request
    ) {
        return Result.success(generationService.saveDraft(generationId, request));
    }

    @PostMapping("/api/test-case-generations/{generationId}/retry")
    public ResponseEntity<Result<CreateAiTestGenerationVO>> retry(
            @PathVariable String generationId, @RequestBody com.example.pojo.dto.RetryAiTaskDTO request,
            @RequestHeader("Idempotency-Key") String idempotencyKey) {
        return ResponseEntity.accepted().body(Result.success(generationService.retry(generationId, request, idempotencyKey)));
    }

    @PostMapping("/api/test-case-generations/{generationId}/promote")
    public ResponseEntity<Result<PromoteAiTestInputVO>> promote(
            @PathVariable("generationId") String generationId,
            @RequestBody PromoteAiTestInputDTO request
    ) {
        var result=generationService.promote(generationId,request);
        return ResponseEntity.status(result.getOperation()!=null && !result.getOperation().effective() ? 202 : 200).body(Result.success(result));
    }
}
