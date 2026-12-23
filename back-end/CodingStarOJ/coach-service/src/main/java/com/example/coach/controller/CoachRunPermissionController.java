package com.example.coach.controller;

import com.example.coach.service.CoachSessionService;

import com.example.common.coach.CoachRunPermission;
import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class CoachRunPermissionController {
    private final CoachSessionService sessions;

    @GetMapping("/internal/coach/runs/{taskId}/permission")
    public ResponseEntity<Result<CoachRunPermission>> permission(@PathVariable UUID taskId,
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        if (!"oj-problem".equals(caller)) throw new BusinessException(403, "COACH_ACCESS_DENIED");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(sessions.permission(taskId)));
    }
}
