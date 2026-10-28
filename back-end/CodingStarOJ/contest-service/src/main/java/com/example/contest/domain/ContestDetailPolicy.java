package com.example.contest.domain;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.enums.ContestStatus;
import com.example.contest.mapper.ContestProblemMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Contest-owned detail admission, separate from the problem consumer's visibility adapter. */
@Service
@RequiredArgsConstructor
public class ContestDetailPolicy {
    private final ContestProblemMapper contestProblemMapper;
    private final LocalContestFactsDirectory facts;
    private final Clock clock;

    private LocalDateTime now() { return LocalDateTime.now(clock); }
    private Set<Long> hiddenProblemIds(List<Long> ids) { return facts.hiddenProblemIds(ids); }

    public boolean problemsHiddenInDetail(ContestEntity contest, boolean teacher, boolean registered,
                                          LocalDateTime now) {
        if (teacher) return false;
        if (contest == null) return true;
        LocalDateTime effectiveNow = now == null ? now() : now;
        ContestStatus status = ContestStatus.from(contest.getStatus());
        // Branch (1) fails closed: DRAFT, CANCELLED, or before the start (a missing start_at counts
        // as "before start").
        if (status == ContestStatus.DRAFT || status == ContestStatus.CANCELLED
                || contest.getStartAt() == null || effectiveNow.isBefore(contest.getStartAt())) {
            return true;
        }
        // Branch (2): inside the window only registered callers see the problem set. This is
        // independent of problems_public, so the switch can never open the set early.
        if (contest.getEndAt() == null) {
            // Fail closed: without an end timestamp the phase cannot be derived, so the set stays
            // hidden even from registered callers.
            return true;
        }
        if (effectiveNow.isBefore(contest.getEndAt())) {
            return !registered;
        }
        // Branch (3): after the end the outcome follows public-library visibility. Registered
        // participants keep review access; anonymous viewers need this contest to have released
        // its problems and no other referencing contest to still hide them.
        if (registered) return false;
        if (!Boolean.TRUE.equals(contest.getProblemsPublic())) return true;
        return anyProblemStillHidden(contest.getId());
    }

    /** True when at least one problem of the contest is still hidden by any referencing contest. */
    private boolean anyProblemStillHidden(Long contestId) {
        if (contestId == null) return false;
        List<Long> problemIds = contestProblemMapper.selectList(
                        Wrappers.<ContestProblemEntity>lambdaQuery()
                                .eq(ContestProblemEntity::getContestId, contestId))
                .stream()
                .map(ContestProblemEntity::getProblemId)
                .filter(Objects::nonNull)
                .toList();
        if (problemIds.isEmpty()) return false;
        Set<Long> hidden = hiddenProblemIds(problemIds);
        return hidden != null && !hidden.isEmpty();
    }

}
