package com.example.clients.submission;

import com.example.common.exception.BusinessException;
import com.example.common.properties.SubmissionServiceProperties;
import com.example.pojo.submission.SubmissionFacts;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.IntStream;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RemoteSubmissionFactsDirectoryTests {
    private final ObjectMapper mapper = JsonMapper.builderWithJackson2Defaults().build();
    private HttpServer server;
    private RemoteSubmissionFactsDirectory directory;
    private Object response;
    private Function<JsonNode, Object> answers;
    private SubmissionServiceProperties properties;
    private final List<JsonNode> requests = new ArrayList<>();
    private final CountDownLatch releaseBody = new CountDownLatch(1);
    private boolean blockedBody;

    @BeforeEach void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            var query = mapper.readTree(exchange.getRequestBody().readAllBytes());
            requests.add(query);
            assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Token")).isEqualTo("fixture-core-token");
            assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Caller")).isEqualTo("oj-core");
            if (blockedBody) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, 100);
                exchange.getResponseBody().write("{}".getBytes());
                exchange.getResponseBody().flush();
                try { releaseBody.await(3, TimeUnit.SECONDS); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                exchange.close();
                return;
            }
            byte[] bytes = mapper.writeValueAsBytes(Map.of("code", 200, "data", answers == null ? response : answers.apply(query)));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        properties = new SubmissionServiceProperties();
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setToken("fixture-core-token");
        directory = new RemoteSubmissionFactsDirectory(properties, mapper, mock(LoadBalancerClient.class));
    }

    @AfterEach void tearDown() { releaseBody.countDown(); server.stop(0); }

    @Test
    void aPageThatSkipsRowsCannotBecomeACompleteContestResult() {
        var start = LocalDateTime.parse("2026-10-23T10:00:00");
        var end = start.plusHours(1);
        var row = new SubmissionFacts.Summary(1L, 11L, 7L, 3L, "FINISHED", "ACCEPTED", null, 0L, start, false);
        response = new SubmissionFacts.ContestPage(1, 3L, start, end, UUID.randomUUID().toString(),
                Instant.now(), 0, 500, 501, 0, false, List.of(row));
        assertThatThrownBy(() -> directory.contestSnapshot(3L, start, end))
                .isInstanceOf(BusinessException.class).hasMessage("SUBMISSION_FACTS_UNAVAILABLE");
    }

    @Test
    void allPagesAreReadBeforeReturningOneVersionAndPendingCount() {
        var rows = rows();
        String version = UUID.randomUUID().toString();
        Instant observed = Instant.now();
        answers = query -> page(rows, query.path("offset").asInt(), version, observed);
        var result = directory.contestSnapshot(3L, rows.getFirst().createdAt(), rows.getFirst().createdAt().plusHours(1));
        assertThat(result.rows()).hasSize(501);
        assertThat(result.pendingCount()).isEqualTo(1);
        assertThat(result.rows().getLast().submissionId()).isEqualTo(501);
        assertThat(result.version()).isEqualTo(version);
        assertThat(requests).hasSize(2);
        assertThat(requests.get(1).path("version").asText()).isEqualTo(version);
        assertThat(requests.get(1).path("offset").asInt()).isEqualTo(500);
    }

    @Test
    void changedVersionsAndDuplicateIdsAreRejectedInsteadOfMixingPages() {
        var rows = rows();
        Instant observed = Instant.now();
        answers = query -> page(rows, query.path("offset").asInt(), UUID.randomUUID().toString(), observed);
        assertThatThrownBy(() -> directory.contestSnapshot(3L, rows.getFirst().createdAt(), rows.getFirst().createdAt().plusHours(1)))
                .isInstanceOf(BusinessException.class);
        var duplicates = new ArrayList<>(rows);
        duplicates.set(1, rows.getFirst());
        response = page(duplicates, 0, UUID.randomUUID().toString(), observed);
        answers = null;
        assertThatThrownBy(() -> directory.contestSnapshot(3L, rows.getFirst().createdAt(), rows.getFirst().createdAt().plusHours(1)))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void solvedBatchesAreCompleteAndBoundToTheRequestedUser() {
        answers = query -> {
            var ids = query.path("problemIds").valueStream().map(JsonNode::asLong).toList();
            return new SubmissionFacts.Solved(11L, ids, Set.of(ids.getFirst()));
        };
        var ids = IntStream.rangeClosed(1, 401).mapToObj(i -> (long) i).toList();
        assertThat(directory.solvedProblemIds(11L, ids)).containsExactlyInAnyOrder(1L, 201L, 401L);
        assertThat(requests).hasSize(3);
        answers = null;
        response = new SubmissionFacts.Solved(12L, List.of(7L), Set.of(7L));
        assertThatThrownBy(() -> directory.solvedProblemIds(11L, List.of(7L))).isInstanceOf(BusinessException.class);
    }

    @Test
    void summariesMustAccountForEveryRequestedIdAndWrongSamplesCannotEscapeTheProblemScope() {
        var row = rows().getFirst();
        response = new SubmissionFacts.Summaries(List.of(1L, 9L), List.of(row), Set.of(9L));
        assertThat(directory.summaries(List.of(1L, 9L)).missingIds()).containsExactly(9L);
        response = new SubmissionFacts.Summaries(List.of(1L, 9L), List.of(row), Set.of());
        assertThatThrownBy(() -> directory.summaries(List.of(1L, 9L))).isInstanceOf(BusinessException.class);
        response = new SubmissionFacts.WrongSamples(7L, 1, true, List.of(new SubmissionFacts.WrongSample(1L, 8L, "CPP17", "secret")));
        assertThatThrownBy(() -> directory.wrongSamples(7L, 1)).isInstanceOf(BusinessException.class);
    }

    @Test
    @org.junit.jupiter.api.Timeout(3)
    void aStalledResponseBodyHasACompleteDeadline() {
        blockedBody = true;
        properties.setTimeoutMs(150);
        assertThatThrownBy(() -> directory.solvedProblemIds(11L, List.of(7L))).isInstanceOf(BusinessException.class);
    }

    @Test
    void incompleteWrongSourceIsNotASuccessfulSampleSet() {
        response = new SubmissionFacts.WrongSamples(7L, 1, true,
                List.of(new SubmissionFacts.WrongSample(1L, 7L, "CPP17", null)));
        assertThatThrownBy(() -> directory.wrongSamples(7L, 1))
                .isInstanceOf(BusinessException.class).hasMessage("SUBMISSION_FACTS_UNAVAILABLE");
    }

    private List<SubmissionFacts.Summary> rows() {
        var start = LocalDateTime.parse("2026-10-23T10:00:00");
        return IntStream.rangeClosed(1, 501).mapToObj(id -> new SubmissionFacts.Summary((long) id, 11L, 7L, 3L,
                id == 501 ? "RETRY_PENDING" : "FINISHED", id == 501 ? "PENDING" : "ACCEPTED", null,
                2L, start.plusSeconds(id - 1), id == 501)).toList();
    }

    private SubmissionFacts.ContestPage page(List<SubmissionFacts.Summary> rows, int offset, String version, Instant observed) {
        var start = LocalDateTime.parse("2026-10-23T10:00:00");
        int next = Math.min(offset + 500, rows.size());
        return new SubmissionFacts.ContestPage(1, 3L, start, start.plusHours(1), version, observed,
                offset, next, rows.size(), 1, next == rows.size(), rows.subList(offset, next));
    }
}
