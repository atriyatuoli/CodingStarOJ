package com.example.submission.service.impl;

import com.example.common.exception.BusinessException;
import com.example.pojo.submission.LeaderboardEvents;
import com.example.submission.leaderboard.LeaderboardEventRow;
import com.example.submission.mapper.LeaderboardEventMapper;
import com.example.submission.service.LeaderboardQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/** Read the stream watermark and the corresponding facts from a single snapshot. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class LeaderboardQueryServiceImpl implements LeaderboardQueryService {
    private static final int REPLAY_LIMIT = 500;
    private final LeaderboardEventMapper events;
    private final Clock clock;

    @Override
    public LeaderboardEvents.Progress progress(LeaderboardEvents.Query query) {
        var stream = events.stream(query.contestId());
        var counts = events.counts(query);
        return new LeaderboardEvents.Progress(1, query.contestId(), stream == null ? null : stream.epoch(),
                stream == null ? 0 : stream.lastSequence(), counts.total(), counts.pending(), clock.instant(),
                counts.total() == counts.recorded());
    }

    @Override
    public LeaderboardEvents.Page replay(LeaderboardEvents.Replay query) {
        var stream = events.stream(query.contestId());
        String epoch = stream == null ? null : stream.epoch();
        long high = stream == null ? 0 : stream.lastSequence();
        if ((query.epoch() != null && !query.epoch().equals(epoch)) || query.through() > high) {
            throw new BusinessException(409, "LEADERBOARD_STREAM_CHANGED");
        }
        var page = events.replay(query, REPLAY_LIMIT).stream().map(LeaderboardEventRow::event).toList();
        long next = page.isEmpty() ? query.after() : page.getLast().sequence();
        if (next < query.through() && page.size() < REPLAY_LIMIT) {
            throw new BusinessException(503, "LEADERBOARD_EVENT_GAP");
        }
        return new LeaderboardEvents.Page(1, query.contestId(), epoch, query.after(), query.through(),
                next, next == query.through(), page);
    }
}
