package com.example.coach;

import com.example.common.exception.BusinessException;
import com.example.common.result.Result;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.enums.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.time.Clock;

@RestController
@RequireRole(UserRole.STUDENT)
@RequiredArgsConstructor
class PracticeController {
    private final CurrentUserAccess access;
    private final PracticeAccess practice;
    record Eligibility(boolean allowed, long userId) {}

    @GetMapping("/api/coach/practice/eligibility")
    Result<Eligibility> eligibility(@RequestParam String problemKey) {
        var user = access.requireCurrentUser();
        practice.check(user, problemKey);
        return Result.success(new Eligibility(true, user.userId()));
    }
}

@org.springframework.stereotype.Service
@RequiredArgsConstructor
class PracticeAccess {
    private final CoachRemote remote;
    private final CoachAssignments assignments;
    private final CoachSettings settings;
    private final Clock clock;

    CoachRemote.Topic check(CurrentUser user, String key) {
        if (user == null || user.role() != UserRole.STUDENT || !settings.isEnabled()
                || (!settings.getPilotUserIds().isEmpty() && !settings.getPilotUserIds().contains(user.userId())))
            throw new BusinessException(403, "当前无法使用练习教练");
        if (key == null || key.isBlank() || key.length() > 64)
            throw new BusinessException(400, "请填写题号");
        var topic = remote.topic(key);
        if (topic == null || topic.problemId() <= 0 || topic.statement() == null || topic.statement().isBlank()
                || assignments.restricted(user.userId(), topic.problemId(), clock.instant()))
            throw new BusinessException(403, "当前题目暂时不能辅导");
        return topic;
    }
}
