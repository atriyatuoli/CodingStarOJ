package com.example.submission.service;

import com.example.pojo.submission.LeaderboardEvents;

public interface LeaderboardQueryService {
    LeaderboardEvents.Progress progress(LeaderboardEvents.Query query);
    LeaderboardEvents.Page replay(LeaderboardEvents.Replay query);
}
