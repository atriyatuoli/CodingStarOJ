package com.example.pojo.submission;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Pattern;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/** Internal-only read contracts. No user names, test data or execution output. */
public final class SubmissionFacts {
    public static final int MAX_IDS = 200;
    public static final int PAGE_SIZE = 500;
    public static final int MAX_CONTEST_ROWS = 10000;
    public static final int MAX_WRONG_SOURCE_BYTES = 65536;
    public static final int MAX_WRONG_TOTAL_BYTES = 4 * 1024 * 1024;

    private SubmissionFacts() { }

    public record SolvedQuery(@NotNull @Positive Long userId,
                              @NotEmpty @Size(max = MAX_IDS) List<@NotNull @Positive Long> problemIds) { }

    public record Solved(Long userId, List<Long> problemIds, Set<Long> solvedProblemIds) { }

    public record WrongQuery(@NotNull @Positive Long problemId, @Min(1) @Max(100) int limit) { }

    public record WrongSample(Long submissionId, Long problemId, String language, String sourceCode) {
        @Override public String toString() {
            return "WrongSample[submissionId=" + submissionId + ", problemId=" + problemId + ", language=" + language + "]";
        }
    }

    public record WrongSamples(Long problemId, int limit, boolean complete, List<WrongSample> samples) {
        public WrongSamples { samples = List.copyOf(samples); }
    }

    public record IdsQuery(@NotEmpty @Size(max = MAX_IDS) List<@NotNull @Positive Long> submissionIds) { }

    public record Summaries(List<Long> submissionIds, List<Summary> found, Set<Long> missingIds) {
        public Summaries { submissionIds = List.copyOf(submissionIds); found = List.copyOf(found); missingIds = Set.copyOf(missingIds); }
    }

    public record Summary(Long submissionId, Long userId, Long problemId, Long contestId,
                          String status, String verdict, Long score, Long evaluationRound,
                          LocalDateTime createdAt, boolean evaluationPending) { }

    public record ContestQuery(@NotNull @Positive Long contestId,
                               @NotNull LocalDateTime startAt, @NotNull LocalDateTime endAt,
                               @Pattern(regexp = "[a-f0-9-]{36}") String version,
                               @Min(0) @Max(MAX_CONTEST_ROWS) int offset) {
        @AssertTrue public boolean isValidWindow() {
            return startAt != null && endAt != null && startAt.isBefore(endAt)
                    && (version != null || offset == 0);
        }
    }

    public record ContestPage(int schemaVersion, Long contestId, LocalDateTime startAt, LocalDateTime endAt,
                              String version, Instant observedAt, int offset, int nextOffset,
                              int totalRows, long pendingCount, boolean complete, List<Summary> rows) {
        public ContestPage { rows = List.copyOf(rows); }
    }

    public record ContestSnapshot(String version, Instant observedAt, long pendingCount, List<Summary> rows) {
        public ContestSnapshot { rows = List.copyOf(rows); }
    }
}
