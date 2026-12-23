package com.example.coach.controller;

import com.example.coach.service.PracticeAccess;
import com.example.common.result.Result;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.CoachChatEligibilityVO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequireRole(UserRole.STUDENT)
@RequiredArgsConstructor
public class PracticeController {
    private final CurrentUserAccess access;
    private final PracticeAccess practice;

    @GetMapping("/api/coach/practice/eligibility")
    public Result<CoachChatEligibilityVO> eligibility(@RequestParam String problemKey) {
        var user = access.requireCurrentUser();
        practice.check(user, problemKey);
        return Result.success(new CoachChatEligibilityVO(true, user.userId()));
    }
}
