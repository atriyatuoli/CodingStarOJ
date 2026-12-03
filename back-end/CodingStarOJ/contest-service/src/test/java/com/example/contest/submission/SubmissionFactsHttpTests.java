package com.example.contest.submission;

import com.example.submission.facts.LocalSubmissionFactsDirectory;
import com.example.submission.facts.SubmissionFactsController;
import com.example.submission.facts.SubmissionSnapshotStore;

import com.example.common.properties.JudgeProperties;
import com.example.common.web.config.BrowserSecurityConfig;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.submission.mapper.SubmissionFactsMapper;
import com.example.pojo.submission.SubmissionFacts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.stream.IntStream;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = SubmissionFactsHttpTests.Application.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "management.endpoint.health.group.readiness.include=readinessState",
        "service.internal.caller-tokens.oj-core=fixture-core-token",
        "service.internal.caller-tokens.oj-contest=fixture-contest-token"})
@AutoConfigureMockMvc
class SubmissionFactsHttpTests {
    @Autowired private MockMvc client;
    @Autowired private SubmissionFactsMapper store;

    @BeforeEach void setUp() { reset(store); }

    @Test
    void solvedFactsAreAuthenticatedAndRestrictedToTheRequestedUserAndProblems() throws Exception {
        when(store.solved(11L, List.of(7L, 8L))).thenReturn(List.of(7L));
        client.perform(post("/internal/v1/submissions/facts/solved")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":11,\"problemIds\":[7,8]}"))
                .andExpect(status().isUnauthorized());
        client.perform(post("/internal/v1/submissions/facts/solved")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":11,\"problemIds\":[7,8]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.solvedProblemIds[0]").value(7))
                .andExpect(jsonPath("$.data.solvedProblemIds.length()").value(1));
    }

    @Test
    void contestPagesKeepOneImmutableVersionIncludingPendingFactsDuringResultChanges() throws Exception {
        LocalDateTime start = LocalDateTime.parse("2026-10-23T10:00:00");
        LocalDateTime end = start.plusHours(1);
        var rows = IntStream.rangeClosed(1, 501).mapToObj(id -> new SubmissionFacts.Summary(
                (long) id, 11L, 7L, 3L, id == 501 ? "RETRY_PENDING" : "FINISHED",
                id == 501 ? "PENDING" : "ACCEPTED", null, 2L, start.plusSeconds(id), id == 501)).toList();
        when(store.contestRows(3L, start, end, 10001)).thenReturn(rows);
        String first = client.perform(post("/internal/v1/submissions/facts/contest")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"contestId":3,"startAt":"2026-10-23T10:00:00","endAt":"2026-10-23T11:00:00","offset":0}
                                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.rows.length()").value(500))
                .andExpect(jsonPath("$.data.complete").value(false))
                .andExpect(jsonPath("$.data.pendingCount").value(1))
                .andReturn().getResponse().getContentAsString();
        String version = tools.jackson.databind.json.JsonMapper.builderWithJackson2Defaults().build()
                .readTree(first).path("data").path("version").asText();
        when(store.contestRows(3L, start, end, 10001)).thenReturn(List.of());
        client.perform(post("/internal/v1/submissions/facts/contest")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"contestId":3,"startAt":"2026-10-23T10:00:00","endAt":"2026-10-23T11:00:00","offset":500,"version":"%s"}
                                """.formatted(version)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.rows.length()").value(1))
                .andExpect(jsonPath("$.data.rows[0].submissionId").value(501))
                .andExpect(jsonPath("$.data.pendingCount").value(1))
                .andExpect(jsonPath("$.data.totalRows").value(501))
                .andExpect(jsonPath("$.data.complete").value(true));
    }

    @Test
    void limitedWrongSourcesStayInternalAndOrdinarySummariesNeverIncludeSourcesOrOutputs() throws Exception {
        when(store.wrongSamples(7L, 1)).thenReturn(List.of(new SubmissionFacts.WrongSample(42L, 7L, "CPP17", "private-student-source")));
        client.perform(post("/internal/v1/submissions/facts/wrong-samples")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"problemId\":7,\"limit\":1}"))
                .andExpect(status().isUnauthorized());
        client.perform(post("/internal/v1/submissions/facts/wrong-samples")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"problemId\":7,\"limit\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.samples[0].sourceCode").value("private-student-source"));
        when(store.summaries(List.of(42L, 43L))).thenReturn(List.of(new SubmissionFacts.Summary(42L, 11L, 7L,
                null, "FINISHED", "WRONG_ANSWER", null, 0L, LocalDateTime.parse("2026-10-23T10:00:00"), false)));
        client.perform(post("/internal/v1/submissions/facts/summaries")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"submissionIds\":[42,43]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].sourceCode").doesNotExist())
                .andExpect(jsonPath("$.data.found[0].stdout").doesNotExist())
                .andExpect(jsonPath("$.data.missingIds[0]").value(43));
    }

    @Test
    void aDifferentAuthenticatedDomainCannotReadStudentWrongSourceCode() throws Exception {
        when(store.wrongSamples(7L, 1)).thenReturn(List.of(new SubmissionFacts.WrongSample(42L, 7L, "CPP17", "private-student-source")));
        client.perform(post("/internal/v1/submissions/facts/wrong-samples")
                        .header("X-Internal-Caller", "oj-contest").header("X-Internal-Token", "fixture-contest-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"problemId\":7,\"limit\":1}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidLimitsAndUnavailableFactsAreExplicitErrors() throws Exception {
        for (String limit : List.of("0", "101")) {
            client.perform(post("/internal/v1/submissions/facts/wrong-samples")
                            .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"problemId\":7,\"limit\":" + limit + "}"))
                    .andExpect(status().isBadRequest());
        }
        when(store.solved(11L, List.of(7L))).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("private-storage-details"));
        client.perform(post("/internal/v1/submissions/facts/solved")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":11,\"problemIds\":[7]}"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.message").value("SUBMISSION_FACTS_UNAVAILABLE"));
    }

    @Test
    void aMissingOrOversizedSnapshotCannotBeReturnedAsAnEmptyCompleteVersion() throws Exception {
        client.perform(post("/internal/v1/submissions/facts/contest")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"contestId":3,"startAt":"2026-10-23T10:00:00","endAt":"2026-10-23T11:00:00","offset":500,"version":"00000000-0000-0000-0000-000000000000"}
                                """))
                .andExpect(status().isServiceUnavailable());
        var start = LocalDateTime.parse("2026-10-23T10:00:00");
        var row = new SubmissionFacts.Summary(1L, 11L, 7L, 3L, "FINISHED", "ACCEPTED", null, 0L, start, false);
        when(store.contestRows(3L, start, start.plusHours(1), 10001)).thenReturn(java.util.Collections.nCopies(10001, row));
        client.perform(post("/internal/v1/submissions/facts/contest")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"contestId":3,"startAt":"2026-10-23T10:00:00","endAt":"2026-10-23T11:00:00","offset":0}
                                """))
                .andExpect(status().isServiceUnavailable());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @ConfigurationPropertiesScan("com.example.common.properties")
    @ComponentScan("com.example.common.web.internal")
    @Import({JudgeProperties.class, BrowserSecurityConfig.class, GlobalExceptionHandler.class,
            LocalSubmissionFactsDirectory.class, SubmissionSnapshotStore.class, SubmissionFactsController.class})
    static class Application {
        @Bean SubmissionFactsMapper submissionFactsMapper() { return mock(SubmissionFactsMapper.class); }
        @Bean Clock clock() { return Clock.systemUTC(); }
    }
}
