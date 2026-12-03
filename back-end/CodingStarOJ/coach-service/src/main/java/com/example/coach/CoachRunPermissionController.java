package com.example.coach;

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
class CoachRunPermissionController {
    private final CoachSessions sessions;

    @GetMapping("/internal/coach/runs/{taskId}/permission")
    public ResponseEntity<Result<CoachRunPermission>> permission(@PathVariable UUID taskId,
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        if (!"oj-problem".equals(caller)) throw new BusinessException(403, "COACH_ACCESS_DENIED");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(sessions.permission(taskId)));
    }
}
