package com.example.contest.domain;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.contest.ContestFactsDirectory;
import com.example.common.exception.BusinessException;
import com.example.pojo.dto.ContestAdmissionDTO;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ContestRegistrationEntity;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.vo.ContestAdmissionVO;
import com.example.pojo.vo.ContestScoringContextVO;
import com.example.contest.mapper.ContestMapper;
import com.example.contest.mapper.ContestProblemMapper;
import com.example.contest.mapper.ContestRegistrationMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/** Only these three mappers belong to this read-only provider; no callbacks to other domains. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class LocalContestFactsDirectory implements ContestFactsDirectory {
    private final ContestMapper contests;
    private final ContestProblemMapper links;
    private final ContestRegistrationMapper registrations;
    private final Clock clock;

    @Override
    public ContestAdmissionVO admit(Long contestId, ContestAdmissionDTO request) {
        ContestEntity contest = query(() -> contests.selectById(contestId));
        if (contest == null || !"PUBLISHED".equals(contest.getStatus())) {
            throw new BusinessException(404, "CONTEST_NOT_FOUND");
        }
        if (contest.getStartAt() == null || contest.getEndAt() == null) throw unavailable();
        if (!request.teacher()) {
            if (request.receivedAt().isBefore(contest.getStartAt())) {
                throw new BusinessException(409, "CONTEST_NOT_STARTED");
            }
            if (!request.receivedAt().isBefore(contest.getEndAt())) {
                throw new BusinessException(409, "CONTEST_ENDED");
            }
        }
        if (!contest.getStartAt().isBefore(contest.getEndAt())) throw unavailable();
        ContestScoringContextVO scoring = context(contest, request.problemId());
        if (!request.teacher() && query(() -> registrations.selectCount(Wrappers.<ContestRegistrationEntity>lambdaQuery()
                .eq(ContestRegistrationEntity::getContestId, contestId)
                .eq(ContestRegistrationEntity::getUserId, request.userId()))) == 0) {
            throw new BusinessException(403, "NOT_REGISTERED");
        }
        return new ContestAdmissionVO(contestId, request.problemId(), request.userId(), request.receivedAt(),
                scoring.scoringMode(), scoring.problemScore(), request.teacher());
    }

    @Override
    public Set<Long> hiddenProblemIds(Collection<Long> problemIds) {
        if (problemIds.isEmpty()) return Set.of();
        return new LinkedHashSet<>(requireResult(query(() -> links.selectHiddenProblemIds(problemIds, LocalDateTime.now(clock)))));
    }

    @Override
    public List<Long> protectingContestIds(Long problemId) {
        return requireResult(query(() -> links.selectProtectingContestIds(problemId, LocalDateTime.now(clock))));
    }

    @Override
    public List<Long> affectedContestIds(Long problemId) {
        return requireResult(query(() -> links.selectLiveContestIdsByProblemAll(problemId, LocalDateTime.now(clock))));
    }

    @Override
    public ContestScoringContextVO scoringContext(Long contestId, Long problemId) {
        ContestEntity contest = query(() -> contests.selectById(contestId));
        if (contest == null) throw new BusinessException(404, "CONTEST_NOT_FOUND");
        return context(contest, problemId);
    }

    private ContestScoringContextVO context(ContestEntity contest, Long problemId) {
        ContestProblemEntity link = query(() -> links.selectOne(Wrappers.<ContestProblemEntity>lambdaQuery()
                .eq(ContestProblemEntity::getContestId, contest.getId())
                .eq(ContestProblemEntity::getProblemId, problemId)));
        if (link == null) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        ContestScoringMode mode = ContestScoringMode.from(contest.getScoringMode());
        int score = link.getScore() == null ? 100 : link.getScore();
        if (mode == null || score < 1 || score > 100000) throw unavailable();
        return new ContestScoringContextVO(contest.getId(), problemId, mode, score);
    }

    private List<Long> requireResult(List<Long> result) {
        if (result == null || result.stream().anyMatch(id -> id == null || id <= 0)) throw unavailable();
        return List.copyOf(result);
    }

    private BusinessException unavailable() {
        return new BusinessException(503, "CONTEST_FACTS_UNAVAILABLE");
    }

    private <T> T query(Supplier<T> read) {
        try {
            return read.get();
        } catch (DataAccessException ex) {
            throw unavailable();
        }
    }
}
