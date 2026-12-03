package com.example.contest.service;

import com.example.pojo.vo.LeaderboardVO;

public interface LeaderboardService {
    /**
     * Paged contest leaderboard. Anonymous callers may read it; only nicknames are exposed.
     * Only participants with at least one submission appear.
     */
    LeaderboardVO getLeaderboard(Long contestId, int page, int pageSize);

    /**
     * Teacher-facing leaderboard. Unlike the public endpoint, an UPCOMING contest is readable so
     * teachers can inspect the scoring matrix before the contest starts. CANCELLED stays hidden.
     */
    LeaderboardVO getManagedLeaderboard(Long contestId, int page, int pageSize);
}