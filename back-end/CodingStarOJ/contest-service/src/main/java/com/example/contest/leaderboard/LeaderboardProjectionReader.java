package com.example.contest.leaderboard;

import com.example.common.submission.SubmissionLeaderboardEventsDirectory;
import com.example.pojo.submission.LeaderboardEvents;
import com.example.pojo.submission.SubmissionFacts;
import com.example.pojo.vo.LeaderboardSyncVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/** Fresh source proofs bracket one consistent local projection read; failed proofs can never declare final. */
@Service
@RequiredArgsConstructor
public class LeaderboardProjectionReader {
    private final SubmissionLeaderboardEventsDirectory source;
    private final LeaderboardProjectionStore store;

    public record View(List<SubmissionFacts.Summary> rows,LeaderboardSyncVO sync) {
        public boolean caughtUp() { return sync.status()==LeaderboardSyncVO.Status.UP_TO_DATE; }
    }

    public View read(LeaderboardEvents.Query query) {
        LeaderboardEvents.Progress before=progress(query);
        var snapshot=store.snapshot(query);
        LeaderboardEvents.Progress after=before==null?null:progress(query);
        var current=store.cursor(query.contestId());
        boolean proof=before!=null && after!=null;
        boolean caught=proof && before.complete() && after.complete()
                && Objects.equals(before.epoch(),after.epoch()) && Objects.equals(after.epoch(),snapshot.epoch())
                && before.sequence()==after.sequence() && after.sequence()==snapshot.applied()
                && current.generation()==snapshot.generation() && Objects.equals(current.epoch(),snapshot.epoch())
                && before.pendingCount()==after.pendingCount() && before.totalSubmissions()==after.totalSubmissions()
                && after.totalSubmissions()==snapshot.rows().size()
                && after.pendingCount()==snapshot.rows().stream().filter(SubmissionFacts.Summary::evaluationPending).count();
        var state=snapshot.rebuilding()?LeaderboardSyncVO.Status.REBUILDING:!proof?LeaderboardSyncVO.Status.UNAVAILABLE:
                caught?LeaderboardSyncVO.Status.UP_TO_DATE:LeaderboardSyncVO.Status.CATCHING_UP;
        return new View(snapshot.rows(),new LeaderboardSyncVO(state,snapshot.generation(),snapshot.applied(),after==null?null:after.sequence(),
                after==null?null:Math.max(0,after.sequence()-snapshot.applied()),after==null?null:after.pendingCount(),0,
                after==null?null:after.observedAt(),snapshot.lastEventAt()));
    }

    private LeaderboardEvents.Progress progress(LeaderboardEvents.Query query) {
        try { return source.progress(query); }
        catch(com.example.common.exception.BusinessException ex) { return null; }
    }
}
