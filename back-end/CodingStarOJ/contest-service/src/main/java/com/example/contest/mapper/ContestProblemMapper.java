package com.example.contest.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.ContestProblemEntity;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

public interface ContestProblemMapper extends BaseMapper<ContestProblemEntity> {
    /**
     * Subset of the given problem ids that stay hidden from the public library right now.
     *
     * <p>Hidden-first union across every contest referencing the problem:
     * (a) a PUBLISHED contest that has not ended yet, or (b) an ENDED/CANCELLED contest whose
     * contest-level {@code problems_public} switch is off. A DRAFT reference never hides.</p>
     */
    List<Long> selectHiddenProblemIds(@Param("problemIds") Collection<Long> problemIds,
                                      @Param("now") LocalDateTime now);

    /**
     * Contests that still protect the problem's sample cases, limits and publication state:
     * DRAFT or PUBLISHED-and-not-yet-ended. A non-empty result freezes those fields.
     */
    List<Long> selectProtectingContestIds(@Param("problemId") Long problemId,
                                          @Param("now") LocalDateTime now);

    /**
     * Not-yet-ended contests (DRAFT, or PUBLISHED with {@code end_at > now}) that reference the
     * problem and must be rejudged after a fix. CANCELLED and already-ended contests are excluded.
     */
    List<Long> selectLiveContestIdsByProblemAll(@Param("problemId") Long problemId,
                                                @Param("now") LocalDateTime now);

    /** Locks the contest problem row for the current transaction. */
    Long lockById(@Param("id") Long id);
}