package com.example.contest.service.impl;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestRegistrationEntity;
import com.example.pojo.enums.ContestStatus;
import com.example.common.web.auth.CurrentUser;
import com.example.contest.mapper.ContestMapper;
import com.example.contest.mapper.ContestRegistrationMapper;
import com.example.contest.service.ContestRegistrationService;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * 竞赛报名服务：学生在报名窗口内自助报名，重复报名保持幂等。
 */
@Service
@RequiredArgsConstructor
public class ContestRegistrationServiceImpl implements ContestRegistrationService {
    private final ContestMapper contestMapper;
    private final ContestRegistrationMapper contestRegistrationMapper;
    private final CurrentUserAccess userService;
    private final Clock clock;

    /**
     * 报名窗口为左闭右开区间 [registrationStartAt, registrationEndAt)。
     * 已报名直接返回成功；并发插入撞唯一键同样视为成功。
     */
    @Transactional
    @Override
    public boolean register(Long contestId) {
        CurrentUser user = userService.requireCurrentUser();
        ContestEntity contest = contestId == null ? null : contestMapper.selectById(contestId);
        if (contest == null) throw new BusinessException(404, "CONTEST_NOT_FOUND");
        ContestStatus status = ContestStatus.from(contest.getStatus());
        // A draft is indistinguishable from a missing contest, for teachers as well.
        if (status == ContestStatus.DRAFT) throw new BusinessException(404, "CONTEST_NOT_FOUND");
        // Idempotent replay wins even after the window closed or the contest was cancelled.
        if (isRegistered(contestId, user.userId())) return true;
        if (status == ContestStatus.CANCELLED) {
            throw new BusinessException(409, "CONTEST_CANCELLED");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime start = contest.getRegistrationStartAt();
        LocalDateTime end = contest.getRegistrationEndAt();
        if (start == null || end == null) {
            throw new BusinessException(409, "REGISTRATION_CLOSED");
        }
        if (now.isBefore(start)) throw new BusinessException(409, "REGISTRATION_NOT_OPEN");
        if (!now.isBefore(end)) throw new BusinessException(409, "REGISTRATION_CLOSED");
        ContestRegistrationEntity registration = new ContestRegistrationEntity();
        registration.setContestId(contestId);
        registration.setUserId(user.userId());
        registration.setCreatedAt(now);
        try {
            contestRegistrationMapper.insert(registration);
        } catch (DuplicateKeyException ignored) {
            // 并发重复报名由唯一键 uk_contest_registration 兜底，结果仍然是已报名。
        }
        return true;
    }

    @Override
    public boolean isRegistered(Long contestId, Long userId) {
        if (contestId == null || userId == null) return false;
        return contestRegistrationMapper.selectCount(Wrappers.<ContestRegistrationEntity>lambdaQuery()
                .eq(ContestRegistrationEntity::getContestId, contestId)
                .eq(ContestRegistrationEntity::getUserId, userId)) > 0;
    }
}
