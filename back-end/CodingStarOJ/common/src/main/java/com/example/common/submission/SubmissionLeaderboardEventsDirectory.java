package com.example.common.submission;

import com.example.pojo.submission.LeaderboardEvents;

/** Submission-owned durable event replay and authoritative progress, never a temporary row snapshot. */
public interface SubmissionLeaderboardEventsDirectory {
    LeaderboardEvents.Progress progress(LeaderboardEvents.Query query);
    LeaderboardEvents.Page replay(LeaderboardEvents.Replay query);
}
