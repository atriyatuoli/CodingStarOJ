package com.example.assignment.controller;

import com.example.assignment.service.AssignmentService;
import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class AssignmentRestrictionController {
    private final AssignmentService assignments;

    @GetMapping("/internal/assignments/restriction")
    public ResponseEntity<Result<Boolean>> restriction(@RequestParam @Positive long userId,
                                                       @RequestParam @Positive long problemId,
                                                       @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        if (!"oj-coach".equals(caller)) throw new BusinessException(403, "ASSIGNMENT_ACCESS_DENIED");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Result.success(assignments.restricted(userId, problemId)));
    }
}
