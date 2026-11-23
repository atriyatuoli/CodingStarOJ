package com.example.clients.submission;

import cn.hutool.core.collection.ListUtil;
import com.example.common.http.LimitedHttpBodySubscriber;
import com.example.common.http.ServiceHeaders;
import com.example.common.properties.SubmissionServiceProperties;
import com.example.common.submission.SubmissionFactsDirectory;
import com.example.common.submission.SubmissionCommandsDirectory;
import com.example.pojo.submission.RejudgeTerminalCommand;
import com.example.pojo.submission.RejudgeReceipt;
import com.example.pojo.enums.Language;
import com.example.pojo.coach.CoachSubmission;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.pojo.submission.SubmissionFacts;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.example.common.submission.SubmissionFactsDirectory.unavailable;

/** No SQL fallback, redirects or partial success. Each pagination session uses one owner instance. */
@Service
@Primary
@ConditionalOnProperty(name = "submission-service.http-enabled", havingValue = "true")
public class RemoteSubmissionFactsDirectory implements SubmissionFactsDirectory, SubmissionCommandsDirectory,
        com.example.common.submission.SubmissionEvaluationChangesDirectory,
        com.example.common.submission.SubmissionLeaderboardEventsDirectory {
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private static final long READ_BUDGET_NANOS = Duration.ofSeconds(20).toNanos();
    private final SubmissionServiceProperties properties;
    private final ObjectMapper mapper;
    private final LoadBalancerClient loadBalancer;
    private final HttpClient client;

    public RemoteSubmissionFactsDirectory(SubmissionServiceProperties properties, ObjectMapper mapper,
                                           LoadBalancerClient loadBalancer) {
        org.springframework.util.Assert.isTrue(properties.getTimeoutMs() >= 100 && properties.getTimeoutMs() <= 10000,
                "Submission facts timeout must be between 100 and 10000 ms");
        this.properties = properties;
        this.mapper = mapper;
        this.loadBalancer = loadBalancer;
        client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(properties.getTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public Set<Long> solvedProblemIds(Long userId, Collection<Long> problemIds) {
        Set<Long> solved = new LinkedHashSet<>();
        URI origin = origin();
        long deadline = System.nanoTime() + READ_BUDGET_NANOS;
        for (List<Long> batch : ListUtil.partition(problemIds.stream().distinct().toList(), SubmissionFacts.MAX_IDS)) {
            var result = exchange(origin, "solved", new SubmissionFacts.SolvedQuery(userId, batch), SubmissionFacts.Solved.class, deadline);
            if (!userId.equals(result.userId()) || !batch.equals(result.problemIds()) || result.solvedProblemIds() == null
                    || !batch.containsAll(result.solvedProblemIds())) throw unavailable();
            solved.addAll(result.solvedProblemIds());
        }
        return solved;
    }

    @Override
    public List<SubmissionFacts.WrongSample> wrongSamples(Long problemId, int limit) {
        var result = exchange(origin(), "wrong-samples", new SubmissionFacts.WrongQuery(problemId, limit),
                SubmissionFacts.WrongSamples.class, System.nanoTime() + READ_BUDGET_NANOS);
        if (!problemId.equals(result.problemId()) || result.limit() != limit || !result.complete()
                || result.samples() == null || result.samples().size() > limit) throw unavailable();
        Set<Long> seen = new HashSet<>();
        long bytes = 0;
        for (var row : result.samples()) {
            if (row.submissionId() == null || row.submissionId() <= 0 || !seen.add(row.submissionId())
                    || !problemId.equals(row.problemId()) || row.sourceCode() == null) throw unavailable();
            int size = row.sourceCode().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (size > SubmissionFacts.MAX_WRONG_SOURCE_BYTES) throw unavailable();
            bytes += size;
            try { Language.valueOf(row.language()); } catch (RuntimeException ex) { throw unavailable(); }
        }
        if (bytes > SubmissionFacts.MAX_WRONG_TOTAL_BYTES) throw unavailable();
        return result.samples();
    }

    @Override
    public SubmissionFacts.Summaries summaries(Collection<Long> submissionIds) {
        var ids = submissionIds.stream().distinct().toList();
        var found = new ArrayList<SubmissionFacts.Summary>();
        Set<Long> missing = new LinkedHashSet<>();
        URI origin = origin();
        long deadline = System.nanoTime() + READ_BUDGET_NANOS;
        for (List<Long> batch : ListUtil.partition(ids, SubmissionFacts.MAX_IDS)) {
            var result = exchange(origin, "summaries", new SubmissionFacts.IdsQuery(batch), SubmissionFacts.Summaries.class, deadline);
            if (!batch.equals(result.submissionIds()) || result.found() == null || result.missingIds() == null) throw unavailable();
            Set<Long> accounted = new HashSet<>();
            for (var row : result.found()) {
                validate(row);
                if (!batch.contains(row.submissionId()) || !accounted.add(row.submissionId())) throw unavailable();
            }
            for (Long id : result.missingIds()) {
                if (!batch.contains(id) || !accounted.add(id)) throw unavailable();
            }
            if (accounted.size() != batch.size()) throw unavailable();
            found.addAll(result.found());
            missing.addAll(result.missingIds());
        }
        return new SubmissionFacts.Summaries(ids, found, missing);
    }

    @Override
    public SubmissionFacts.ContestSnapshot contestSnapshot(Long contestId, LocalDateTime startAt, LocalDateTime endAt) {
        URI origin = origin();
        long deadline = System.nanoTime() + READ_BUDGET_NANOS;
        var query = new SubmissionFacts.ContestQuery(contestId, startAt, endAt, null, 0);
        SubmissionFacts.ContestPage first = null;
        var rows = new ArrayList<SubmissionFacts.Summary>();
        Set<Long> seen = new HashSet<>();
        while (true) {
            var page = exchange(origin, "contest", query, SubmissionFacts.ContestPage.class, deadline);
            if (page.schemaVersion() != 1 || !contestId.equals(page.contestId()) || !startAt.equals(page.startAt())
                    || !endAt.equals(page.endAt()) || page.version() == null || page.observedAt() == null
                    || page.totalRows() < 0 || page.totalRows() > SubmissionFacts.MAX_CONTEST_ROWS
                    || page.pendingCount() < 0 || page.pendingCount() > page.totalRows()
                    || page.offset() != query.offset() || page.rows() == null
                    || page.rows().size() != Math.min(SubmissionFacts.PAGE_SIZE, page.totalRows() - query.offset())
                    || page.nextOffset() != query.offset() + page.rows().size()
                    || page.complete() != (page.nextOffset() == page.totalRows())) throw unavailable();
            try {
                if (!UUID.fromString(page.version()).toString().equals(page.version())) throw unavailable();
            } catch (IllegalArgumentException ex) { throw unavailable(); }
            if (first == null) first = page;
            else if (!first.version().equals(page.version()) || !first.observedAt().equals(page.observedAt())
                    || first.totalRows() != page.totalRows() || first.pendingCount() != page.pendingCount()) throw unavailable();
            for (var row : page.rows()) {
                validate(row);
                if (!contestId.equals(row.contestId()) || row.createdAt().isBefore(startAt)
                        || !row.createdAt().isBefore(endAt) || !seen.add(row.submissionId())) throw unavailable();
                if (!rows.isEmpty()) {
                    var previous = rows.getLast();
                    int order = previous.createdAt().compareTo(row.createdAt());
                    if (order > 0 || (order == 0 && previous.submissionId() >= row.submissionId())) throw unavailable();
                }
                rows.add(row);
            }
            if (page.complete()) {
                if (rows.size() != first.totalRows()
                        || rows.stream().filter(SubmissionFacts.Summary::evaluationPending).count() != first.pendingCount()) throw unavailable();
                return new SubmissionFacts.ContestSnapshot(first.version(), first.observedAt(), first.pendingCount(), rows);
            }
            if (page.nextOffset() <= query.offset()) throw unavailable();
            query = new SubmissionFacts.ContestQuery(contestId, startAt, endAt, first.version(), page.nextOffset());
        }
    }

    private void validate(SubmissionFacts.Summary row) {
        if (row == null || row.submissionId() == null || row.submissionId() <= 0
                || row.userId() == null || row.userId() <= 0 || row.problemId() == null || row.problemId() <= 0
                || row.createdAt() == null || row.evaluationRound() == null || row.evaluationRound() < 0
                || (row.score() != null && (row.score() < 0 || row.score() > 100000))) throw unavailable();
        try {
            SubmissionStatus.valueOf(row.status());
            Verdict.valueOf(row.verdict());
        } catch (RuntimeException ex) { throw unavailable(); }
        if ((!Set.of("FINISHED", "FAILED").contains(row.status()) || "PENDING".equals(row.verdict()))
                && !row.evaluationPending()) throw unavailable();
    }

    private <T> T exchange(URI origin, String path, Object query, Class<T> type, long deadline) {
        URI uri = origin.resolve("/internal/v1/submissions/" +
                ("rejudges".equals(path) || path.startsWith("evaluation-changes/") || path.startsWith("leaderboard/") ? path : "facts/"+path));
        return request(uri, query, type, deadline);
    }

    public CoachSubmission coachSubmission(Long submissionId, Long userId) {
        var uri = origin().resolve("/internal/coach/submissions/" + submissionId + "?userId=" + userId);
        var row = request(uri, null, CoachSubmission.class, System.nanoTime() + READ_BUDGET_NANOS);
        if (!userId.equals(row.userId()) || row.problemId() == null || row.problemId() <= 0
                || row.evaluationVersion() != null && !row.evaluationVersion().matches("[a-f0-9]{64}")
                || row.sourceCode() == null || row.sourceCode().isBlank() || row.language() == null) throw unavailable();
        return row;
    }

    private <T> T request(URI uri, Object query, Class<T> type, long deadline) {
        long timeout = Math.min(TimeUnit.MILLISECONDS.toNanos(properties.getTimeoutMs()), deadline - System.nanoTime());
        if (timeout <= 0) throw unavailable();
        try {
            var builder = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofNanos(timeout)).header("Content-Type", "application/json")
                    .header(ServiceHeaders.INTERNAL_CALLER, properties.getCallerId())
                    .header(ServiceHeaders.INTERNAL_TOKEN, properties.getToken())
                    .header(ServiceHeaders.REQUEST_ID, ServiceHeaders.currentRequestId());
            var request = (query == null ? builder.GET() :
                    builder.POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(query)))).build();
            var future = client.sendAsync(request, info -> new LimitedHttpBodySubscriber(MAX_RESPONSE_BYTES));
            try {
                var response = future.get(timeout, TimeUnit.NANOSECONDS);
                if (response.statusCode() != 200 || !MediaType.parseMediaType(response.headers()
                        .firstValue("Content-Type").orElse("")).isCompatibleWith(MediaType.APPLICATION_JSON)) throw unavailable();
                var body = mapper.readTree(response.body());
                if (body == null || !body.path("code").isInt() || body.path("code").asInt() != 200
                        || !body.hasNonNull("data")) throw unavailable();
                T result = mapper.readerFor(type).with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).readValue(body.get("data"));
                if (result == null) throw unavailable();
                return result;
            } finally { if (!future.isDone()) future.cancel(true); }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception ex) { throw unavailable(); }
    }

    private URI origin() {
        try {
            URI uri;
            if (properties.isDiscoveryEnabled()) {
                var instance = loadBalancer.choose(properties.getServiceId());
                if (instance == null) throw unavailable();
                uri = instance.getUri();
            } else uri = URI.create(properties.getBaseUrl());
            if (properties.getToken() == null || properties.getToken().isBlank()
                    || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                    || uri.getFragment() != null || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))) throw unavailable();
            return uri;
        } catch (RuntimeException ex) { throw unavailable(); }
    }

    @Override public com.example.pojo.submission.LeaderboardEvents.Progress progress(com.example.pojo.submission.LeaderboardEvents.Query query) {
        var result=exchange(origin(),"leaderboard/progress",query,com.example.pojo.submission.LeaderboardEvents.Progress.class,
                System.nanoTime()+READ_BUDGET_NANOS);
        if(result.schemaVersion()!=1 || !query.contestId().equals(result.contestId()) || result.sequence()<0
                || result.totalSubmissions()<0 || result.pendingCount()<0 || result.pendingCount()>result.totalSubmissions()
                || result.observedAt()==null || (result.epoch()==null && result.sequence()!=0)) throw unavailable();
        if(result.epoch()!=null) requireUuid(result.epoch());
        return result;
    }

    @Override public com.example.pojo.submission.LeaderboardEvents.Page replay(com.example.pojo.submission.LeaderboardEvents.Replay query) {
        var page=exchange(origin(),"leaderboard/replay",query,com.example.pojo.submission.LeaderboardEvents.Page.class,
                System.nanoTime()+READ_BUDGET_NANOS);
        if(page.schemaVersion()!=1 || !query.contestId().equals(page.contestId()) || page.after()!=query.after()
                || page.through()!=query.through() || page.events()==null || page.events().size()>500
                || (query.epoch()!=null && !query.epoch().equals(page.epoch()))) throw unavailable();
        long next=query.after();
        for(var event:page.events()) {
            try { com.example.pojo.submission.LeaderboardEvents.validate(event); }
            catch(IllegalArgumentException ex) { throw unavailable(); }
            if(!query.contestId().equals(event.contestId()) || !java.util.Objects.equals(page.epoch(),event.epoch())
                    || event.sequence()!=++next || next>query.through()) throw unavailable();
        }
        if(page.next()!=next || page.complete()!=(next==query.through()) || (!page.complete() && next==query.after())) throw unavailable();
        return page;
    }

    private static void requireUuid(String value) {
        try { if(!UUID.fromString(value).toString().equals(value)) throw unavailable(); }
        catch(IllegalArgumentException ex) { throw unavailable(); }
    }

    @Override
    public RejudgeReceipt rejudgeTerminal(RejudgeTerminalCommand command) {
        var receipt=exchange(origin(),"rejudges",command,RejudgeReceipt.class,System.nanoTime()+READ_BUDGET_NANOS);
        if (!command.requestId().equals(receipt.requestId()) || receipt.outcome()==null) throw unavailable();
        return receipt;
    }

    @Override public com.example.pojo.submission.EvaluationChangeReceipt prepare(com.example.pojo.submission.EvaluationChangeCommand command) {
        return evaluationChange("prepare",command);
    }
    @Override public com.example.pojo.submission.EvaluationChangeReceipt commit(com.example.pojo.submission.EvaluationChangeCommand command) {
        return evaluationChange("commit",command);
    }
    @Override public com.example.pojo.submission.EvaluationChangeReceipt status(com.example.pojo.submission.EvaluationChangeCommand command) {
        return evaluationChange("status",command);
    }
    private com.example.pojo.submission.EvaluationChangeReceipt evaluationChange(String phase,com.example.pojo.submission.EvaluationChangeCommand command) {
        var result=exchange(origin(),"evaluation-changes/"+phase,command,
                com.example.pojo.submission.EvaluationChangeReceipt.class,System.nanoTime()+READ_BUDGET_NANOS);
        if (!command.requestId().equals(result.requestId())
                || !Set.of("PREPARING","PREPARED","COMMITTED","SUPERSEDED").contains(result.outcome())
                || result.total()<0 || result.completed()<0 || result.superseded()<0 || result.pending()<0
                || result.total()!=result.completed()+result.superseded()+result.pending()) throw unavailable();
        return result;
    }
}
