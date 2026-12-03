package com.example.contest.mapper;

import com.example.pojo.vo.LeaderboardProblemVO;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * Read model for the contest leaderboard. Deliberately returns raw per-submission rows
 * instead of pre-aggregated ranks: ICPC penalty and IOI best-score rules live in Java so
 * they stay unit-testable without a live MySQL.
 */
public interface LeaderboardMapper {
    /** Full problem matrix of the contest, in the order the teacher arranged it. */
    List<LeaderboardProblemVO> selectProblems(@Param("contestId") Long contestId);

    /** Whether the contest has released its problems back to the public library after ending. */
    Boolean selectProblemsPublic(@Param("contestId") Long contestId);

/** Problem ids still hidden because another live or unreleased contest references them. */
    List<Long> selectProblemsHiddenByOtherContests(@Param("contestId") Long contestId,
                                                   @Param("problemIds") List<Long> problemIds,
                                                   @Param("now") java.time.LocalDateTime now);
}
