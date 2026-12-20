package com.example.problem.controller;

import com.example.common.result.Result;
import com.example.pojo.dto.CreateAiProblemGenerationDTO;
import com.example.pojo.dto.PublishAiProblemGenerationDTO;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.AiProblemGenerationVO;
import com.example.pojo.vo.CreateAiProblemGenerationVO;
import com.example.pojo.vo.AiProblemGenerationHealthVO;
import com.example.common.web.auth.RequireRole;
import com.example.problem.service.AiProblemGenerationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/problem-generations")
@RequireRole(UserRole.TEACHER)
@RequiredArgsConstructor
public class AiProblemGenerationController {
    private final AiProblemGenerationService generationService;

    @GetMapping("/health")
    public Result<AiProblemGenerationHealthVO> health() {
        return Result.success(generationService.health());
    }

    @PostMapping("/probe")
    public Result<AiProblemGenerationHealthVO> probe() {
        return Result.success(generationService.probe());
    }

    @PostMapping
    public ResponseEntity<Result<CreateAiProblemGenerationVO>> create(
            @RequestBody CreateAiProblemGenerationDTO request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        return ResponseEntity.accepted().body(Result.success(generationService.create(request, idempotencyKey)));
    }

    @GetMapping
    public Result<AiProblemGenerationService.TaskPage> listMine(@RequestParam(defaultValue = "1") int page) {
        return Result.success(generationService.listMine(page));
    }

    @GetMapping("/{generationId}")
    public Result<AiProblemGenerationVO> get(@PathVariable String generationId) {
        return Result.success(generationService.get(generationId));
    }

    @GetMapping("/{generationId}/review")
    public ResponseEntity<Result<AiProblemGenerationVO>> reviewDetail(@PathVariable String generationId) {
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(Result.success(generationService.reviewDetail(generationId)));
    }

    @PostMapping("/{generationId}/publish")
    public Result<com.example.pojo.vo.AiProblemGenerationPublicationVO> publish(
            @PathVariable String generationId,
            @RequestBody PublishAiProblemGenerationDTO request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        return Result.success(generationService.publish(generationId, request, idempotencyKey));
    }

    public record DraftApproval(String version, boolean confirm) {}

    @PostMapping("/{generationId}/approve-draft")
    public ResponseEntity<Result<CreateAiProblemGenerationVO>> approveDraft(
            @PathVariable String generationId, @RequestBody DraftApproval decision) {
        if (!decision.confirm()) throw new com.example.common.exception.BusinessException(400, "Confirmation required");
        return ResponseEntity.accepted().body(Result.success(generationService.approveDraft(generationId, decision.version())));
    }

    @PostMapping("/{generationId}/retry")
    public ResponseEntity<Result<CreateAiProblemGenerationVO>> retry(
            @PathVariable String generationId, @RequestBody com.example.pojo.dto.RetryAiTaskDTO request,
            @RequestHeader("Idempotency-Key") String idempotencyKey) {
        return ResponseEntity.accepted().body(Result.success(generationService.retry(generationId, request, idempotencyKey)));
    }
}
