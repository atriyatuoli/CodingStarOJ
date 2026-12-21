package com.example.coach;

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
class CoachController {
    private final CoachSessions sessions;
    private final CurrentUserAccess access;
    record Create(boolean consent, String requestId, String providerDisclosure) {}
    record ActionRequest(CoachSessions.Action action, String requestId, String candidateId) {}

    @GetMapping("/submissions/{submission}/eligibility")
    Result<CoachSessions.Eligibility> eligibility(@PathVariable long submission) {
        return Result.success(sessions.eligibility(access.requireCurrentUser(), submission));
    }

    @PostMapping("/submissions/{submission}/sessions")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    Result<CoachSessions.Accepted> create(@PathVariable long submission, @RequestBody Create request) {
        return Result.success(sessions.create(access.requireCurrentUser(),submission,request.consent(),request.requestId(),request.providerDisclosure()));
    }

    @GetMapping("/sessions/{id}")
    Result<CoachSessions.View> read(@PathVariable String id) {
        return Result.success(sessions.read(access.requireCurrentUser(),id));
    }

    record Prediction(String candidateId, String prediction) {}

    @PostMapping("/sessions/{id}/prediction")
    Result<Void> predict(@PathVariable String id, @RequestBody Prediction request) {
        sessions.predict(access.requireCurrentUser(),id,request.candidateId(),request.prediction());
        return Result.success();
    }

    @PostMapping("/sessions/{id}/actions")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    Result<CoachSessions.Accepted> action(@PathVariable String id, @RequestBody ActionRequest request) {
        return Result.success(sessions.action(access.requireCurrentUser(),id,request.action(),request.requestId(),request.candidateId()));
    }

    @RequireRole
    @DeleteMapping("/sessions/{id}")
    Result<Void> delete(@PathVariable String id) {
        sessions.delete(access.requireCurrentUser(),id);
        return Result.success();
    }
}
