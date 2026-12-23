package com.example.coach.service;

import com.example.coach.client.AssignmentAccess;
import com.example.coach.client.CoachRemote;
import com.example.coach.config.CoachSettings;
import com.example.common.exception.BusinessException;
import com.example.common.web.auth.CurrentUser;
import com.example.pojo.enums.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PracticeAccess {
    private final CoachRemote remote;
    private final AssignmentAccess assignments;
    private final CoachSettings settings;

    public CoachRemote.Topic check(CurrentUser user, String key) {
        if (user == null || user.role() != UserRole.STUDENT || !settings.isEnabled()
                || (!settings.getPilotUserIds().isEmpty() && !settings.getPilotUserIds().contains(user.userId())))
            throw new BusinessException(403, "当前无法使用练习教练");
        if (key == null || key.isBlank() || key.length() > 64)
            throw new BusinessException(400, "请填写题号");
        var topic = remote.topic(key);
        if (topic == null || topic.problemId() <= 0 || topic.statement() == null || topic.statement().isBlank())
            throw new BusinessException(403, "当前题目暂时不能辅导");
        if (assignments.restricted(user.userId(), topic.problemId()))
            throw new BusinessException(403, "这道题是进行中的作业，请独立完成。");
        return topic;
    }
}
