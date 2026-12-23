package com.example.coach.controller;

import com.example.coach.service.CoachSessionService;
import com.example.pojo.dto.CoachSessionCreateDTO;
import com.example.pojo.dto.CoachSessionActionDTO;
import com.example.pojo.dto.CoachSessionPredictionDTO;
import com.example.pojo.vo.CoachSessionEligibilityVO;
import com.example.pojo.vo.CoachSessionAcceptedVO;
import com.example.pojo.vo.CoachSessionVO;

import com.example.common.result.Result;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.enums.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/coach")
@RequireRole(UserRole.STUDENT)
@RequiredArgsConstructor
public class CoachController {
    private final CoachSessionService sessions;
    private final CurrentUserAccess access;

    @GetMapping("/submissions/{submission}/eligibility")
    public Result<CoachSessionEligibilityVO> eligibility(@PathVariable long submission) {
        return Result.success(sessions.eligibility(access.requireCurrentUser(), submission));
    }

    @PostMapping("/submissions/{submission}/sessions")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public Result<CoachSessionAcceptedVO> create(@PathVariable long submission, @RequestBody CoachSessionCreateDTO request) {
        return Result.success(sessions.create(access.requireCurrentUser(),submission,request.consent(),request.requestId(),request.providerDisclosure()));
    }

    @GetMapping("/sessions/{id}")
    public Result<CoachSessionVO> read(@PathVariable String id) {
        return Result.success(sessions.read(access.requireCurrentUser(),id));
    }

    @PostMapping("/sessions/{id}/prediction")
    public Result<Void> predict(@PathVariable String id, @RequestBody CoachSessionPredictionDTO request) {
        sessions.predict(access.requireCurrentUser(),id,request.candidateId(),request.prediction());
        return Result.success();
    }

    @PostMapping("/sessions/{id}/actions")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public Result<CoachSessionAcceptedVO> action(@PathVariable String id, @RequestBody CoachSessionActionDTO request) {
        return Result.success(sessions.action(access.requireCurrentUser(),id,request.action(),request.requestId(),request.candidateId()));
    }

    @RequireRole
    @DeleteMapping("/sessions/{id}")
    public Result<Void> delete(@PathVariable String id) {
        sessions.delete(access.requireCurrentUser(),id);
        return Result.success();
    }
}
