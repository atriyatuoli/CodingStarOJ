package com.example.pojo.submission;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/** Submission-owner progress proof. Contains no source code, names or test data. */
public final class LeaderboardEvents {
    private LeaderboardEvents() { }

    public record Query(@NotNull @Positive Long contestId, @NotNull LocalDateTime startAt,
                        @NotNull LocalDateTime endAt) {
        @AssertTrue public boolean isValidWindow() {
            return startAt != null && endAt != null && startAt.isBefore(endAt);
        }
    }

    public record Progress(int schemaVersion, Long contestId, String epoch, long sequence,
                           long totalSubmissions, long pendingCount, Instant observedAt, boolean complete) { }

    public record Replay(@NotNull @Positive Long contestId, @Pattern(regexp = "[a-f0-9-]{36}") String epoch,
                         @Min(0) long after, @Min(0) long through) {
        @AssertTrue public boolean isValidRange() { return through >= after; }
    }

    public record Event(int schemaVersion, String eventId, Long contestId, String epoch, long sequence,
                        SubmissionFacts.Summary fact, Instant occurredAt) { }

    public static void validate(Event event) {
        try {
            if(event==null || event.schemaVersion()!=1 || event.contestId()==null || event.contestId()<=0
                    || event.sequence()<=0 || event.occurredAt()==null
                    || !java.util.UUID.fromString(event.epoch()).toString().equals(event.epoch())
                    || !java.util.UUID.fromString(event.eventId()).toString().equals(event.eventId())) throw new IllegalArgumentException();
            var fact=event.fact();
            if(fact==null || !event.contestId().equals(fact.contestId()) || fact.submissionId()==null || fact.submissionId()<=0
                    || fact.userId()==null || fact.userId()<=0 || fact.problemId()==null || fact.problemId()<=0
                    || fact.evaluationRound()==null || fact.evaluationRound()<0 || fact.createdAt()==null
                    || (fact.score()!=null && (fact.score()<0 || fact.score()>100000))) throw new IllegalArgumentException();
            com.example.pojo.enums.SubmissionStatus.valueOf(fact.status());
            com.example.pojo.enums.Verdict.valueOf(fact.verdict());
            if(fact.evaluationPending() ? !"QUEUED".equals(fact.status()) || !"PENDING".equals(fact.verdict()) || fact.score()!=null
                    : !java.util.Set.of("FINISHED","FAILED").contains(fact.status()) || "PENDING".equals(fact.verdict())) {
                throw new IllegalArgumentException();
            }
        } catch(RuntimeException ex) { throw new IllegalArgumentException("Invalid leaderboard event"); }
    }

    public record Page(int schemaVersion, Long contestId, String epoch, long after, long through,
                       long next, boolean complete, List<Event> events) {
        public Page { events = List.copyOf(events); }
    }
}
