package com.example.contest.leaderboard;

import com.example.common.exception.BusinessException;
import com.example.common.properties.LeaderboardProperties;
import com.example.common.submission.SubmissionLeaderboardEventsDirectory;
import com.example.pojo.dto.LeaderboardRebuildDTO;
import com.example.pojo.submission.LeaderboardEvents;
import com.example.pojo.vo.LeaderboardRebuildVO;
import com.example.contest.mapper.ContestMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Durable event replay repairs broker gaps and resumes rebuilds after process restarts. */
@Service
@RequiredArgsConstructor
public class LeaderboardProjectionCoordinator {
    private static final Logger log=LoggerFactory.getLogger(LeaderboardProjectionCoordinator.class);
    private final JdbcTemplate db;
    private final ContestMapper contests;
    private final SubmissionLeaderboardEventsDirectory source;
    private final LeaderboardProjectionStore store;
    private final LeaderboardMessageHandler messages;
    private final LeaderboardProperties properties;
    private final io.micrometer.core.instrument.MeterRegistry meters;
    @org.springframework.beans.factory.annotation.Value("${spring.application.name:oj-contest}:${server.port:8082}")
    private String instance;
    private long contestCursor;

    @Scheduled(fixedDelayString="${leaderboard.poll-ms:500}",scheduler="leaderboardScheduler")
    public void catchUp() {
        if(!properties.isConsumerEnabled()) return;
        try {
            var ids=db.queryForList("SELECT id FROM oj_contest WHERE status='PUBLISHED' AND id>? ORDER BY id LIMIT 10",Long.class,contestCursor);
            if(ids.isEmpty()) { contestCursor=0; return; }
            for(Long id:ids) {
                contestCursor=id;
                try { replay(id); }
                catch(RuntimeException ex) {
                    store.unavailable(id);
                    log.warn("Leaderboard replay deferred: contest={}; committed progress is retained",id);
                }
            }
        } catch(RuntimeException ex) { log.warn("Leaderboard replay scan deferred"); }
    }

    private void replay(Long contestId) {
        long started=System.nanoTime();
        try {
            var query=query(contestId);
            var progress=source.progress(query);
            var cursor=store.cursor(contestId);
            if(cursor.epoch()!=null && !cursor.epoch().equals(progress.epoch())) throw new BusinessException(409,"LEADERBOARD_REBUILD_REQUIRED");
            if(cursor.applied()<progress.sequence()) {
                var page=source.replay(new LeaderboardEvents.Replay(contestId,progress.epoch(),cursor.applied(),progress.sequence()));
                for(var event:page.events().stream().limit(properties.getBatchSize()).toList()) {
                    if(!messages.apply(event,cursor.generation())) return;
                }
            }
            store.observed(progress,cursor.generation());
            var applied=store.cursor(contestId);
            long lag=Math.max(0,progress.sequence()-applied.applied());
            if(lag>0 || cursor.applied()<progress.sequence()) {
                log.info("Leaderboard replay: contest={}, generation={}, applied={}, source={}, lag={}, pending={}, instance={}, durationMs={}",
                        contestId,cursor.generation(),applied.applied(),progress.sequence(),lag,progress.pendingCount(),instance,
                        java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
            }
        } finally { meters.timer("codingstar.leaderboard.replay.duration").record(System.nanoTime()-started,java.util.concurrent.TimeUnit.NANOSECONDS); }
    }

    public LeaderboardRebuildVO rebuild(Long contestId,LeaderboardRebuildDTO request) {
        var receipt=store.replayed(contestId,request);
        if(receipt!=null) return receipt;
        // Verify the source before opening the local write transaction or clearing the read model.
        return store.rebuild(source.progress(query(contestId)),request);
    }

    private LeaderboardEvents.Query query(Long contestId) {
        var contest=contests.selectById(contestId);
        if(contest==null) throw new BusinessException(404,"CONTEST_NOT_FOUND");
        return new LeaderboardEvents.Query(contestId,contest.getStartAt(),contest.getEndAt());
    }
}
