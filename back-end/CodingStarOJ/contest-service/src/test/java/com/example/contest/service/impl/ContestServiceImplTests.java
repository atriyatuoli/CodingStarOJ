package com.example.contest.service.impl;

import com.example.common.web.auth.AuthContext;
import com.example.common.web.auth.CurrentUser;
import com.example.pojo.enums.UserRole;
import com.example.contest.domain.ContestHttpFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Existing business rules observed through HTTP and real persistence after asynchronous completion. */
class ContestServiceImplTests extends ContestHttpFixture {
    private Map<String, Object> draft() {
        var request = new LinkedHashMap<String, Object>();
        request.put("title", "Revised");
        request.put("description", "Statement");
        request.put("scoringMode", "ICPC");
        request.put("startAt", "2026-10-27T12:00:00");
        request.put("endAt", "2026-10-27T14:00:00");
        request.put("registrationStartAt", "2026-10-26T10:00:00");
        request.put("registrationEndAt", "2026-10-27T13:00:00");
        request.put("problems", List.of(Map.of("problemKey", "sum", "score", 1)));
        return request;
    }

    private JsonNode update(Map<String, Object> request) throws Exception {
        return settle(data(client.perform(put("/api/admin/contests/9").contentType("application/json")
                .content(json.writeValueAsString(request))).andExpect(status().isAccepted())));
    }

    private JsonNode create(Map<String, Object> request) throws Exception {
        return settle(data(client.perform(post("/api/admin/contests").contentType("application/json")
                .content(json.writeValueAsString(request))).andExpect(status().isAccepted())));
    }

    private void published() {
        db.update("UPDATE oj_contest SET status='PUBLISHED' WHERE id=9");
    }

    @ParameterizedTest
    @CsvSource({"ICPC,37,1", "IOI,250,250"})
    void creationNormalizesTheScoreAccordingToTheScoringMode(String mode, int requested, int expected) throws Exception {
        var request = draft();
        request.put("scoringMode", mode);
        request.put("problems", List.of(Map.of("problemKey", "sum", "score", requested)));
        assertThat(create(request).path("problems").get(0).path("score").asInt()).isEqualTo(expected);
    }

    @Test
    void createRejectsEndAtNotAfterStartAt() throws Exception {
        var request = draft();
        request.put("endAt", request.get("startAt"));
        client.perform(post("/api/admin/contests").contentType("application/json").content(json.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createRejectsNonPositiveIoiScore() throws Exception {
        var request = draft();
        request.put("scoringMode", "IOI");
        request.put("problems", List.of(Map.of("problemKey", "sum", "score", 0)));
        client.perform(post("/api/admin/contests").contentType("application/json").content(json.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createRejectsDuplicateProblemKey() throws Exception {
        var request = draft();
        request.put("problems", List.of(Map.of("problemKey", "sum"), Map.of("problemKey", "sum")));
        client.perform(post("/api/admin/contests").contentType("application/json").content(json.writeValueAsString(request)))
                .andExpect(status().isConflict());
    }

    @Test
    void emptyDraftsAreLegalButCannotBePublished() throws Exception {
        var request = draft();
        request.put("problems", List.of());
        var created = create(request);
        assertThat(created.path("problems").isEmpty()).isTrue();
        client.perform(post("/api/admin/contests/" + created.path("contestId").asLong() + "/publish"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("CONTEST_HAS_NO_PROBLEM"));
    }

    @Test
    void publishAllowsAProblemAlreadyReferencedByAnotherLiveContest() throws Exception {
        published();
        var second = create(draft());
        var applied = settle(data(client.perform(post("/api/admin/contests/" + second.path("contestId").asLong() + "/publish"))
                .andExpect(status().isAccepted())));
        assertThat(applied.path("status").asText()).isEqualTo("PUBLISHED");
    }

    @Test
    void publishedUpdateRejectsChangedProblemSet() throws Exception {
        published();
        client.perform(put("/api/admin/contests/9").contentType("application/json")
                .content("{\"problems\":[{\"problemKey\":\"other\",\"score\":1}]}"))
                .andExpect(status().isConflict());
    }

    @Test
    void publishedUpdateAllowsTitleAndLaterEndAtWhilePreservingFrozenFields() throws Exception {
        published();
        var applied = update(Map.of("title", "Extended", "endAt", "2026-10-27T15:00:00"));
        assertThat(applied.path("title").asText()).isEqualTo("Extended");
        assertThat(applied.path("endAt").asText()).startsWith("2026-10-27T15:00");
        assertThat(applied.path("startAt").asText()).startsWith("2026-10-27T12:00");
        assertThat(applied.path("problems").get(0).path("problemId").asLong()).isEqualTo(7);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-10-27T04:00:00Z", "2026-10-27T04:05:00Z"})
    void cancelRejectsAContestAtOrAfterItsStart(String instant) throws Exception {
        published();
        clock.instant = Instant.parse(instant);
        client.perform(post("/api/admin/contests/9/cancel"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("CONTEST_ALREADY_STARTED"));
    }

    @Test
    void cancelMarksNotYetStartedContestCancelled() throws Exception {
        published();
        var applied = settle(data(client.perform(post("/api/admin/contests/9/cancel")).andExpect(status().isAccepted())));
        assertThat(applied.path("status").asText()).isEqualTo("CANCELLED");
    }

    @Test
    void detailHidesProblemsFromNonTeacherBeforeStart() throws Exception {
        published();
        AuthContext.clear();
        client.perform(get("/api/contests/9")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.problemsHidden").value(true)).andExpect(jsonPath("$.data.problems").isEmpty());
    }

    @Test
    void detailShowsProblemsToTeacherBeforeStart() throws Exception {
        published();
        client.perform(get("/api/contests/9")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.problemsHidden").value(false)).andExpect(jsonPath("$.data.problems[0].problemId").value(7));
    }

    @ParameterizedTest
    @CsvSource({"2026-10-27T04:00:00Z,RUNNING", "2026-10-27T06:00:00Z,ENDED"})
    void phaseFollowsTheSharedClockAtBothBoundaries(String instant, String expected) throws Exception {
        published();
        clock.instant = Instant.parse(instant);
        client.perform(get("/api/contests/9")).andExpect(status().isOk()).andExpect(jsonPath("$.data.phase").value(expected));
    }

    @Test
    void publishRejectsContestStartingAtTheFrozenClock() throws Exception {
        clock.instant = Instant.parse("2026-10-27T04:00:00Z");
        client.perform(post("/api/admin/contests/9/publish"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("CONTEST_START_TIME_ELAPSED"));
    }

    @Test
    void publishWritesUpdatedAtFromTheSharedClock() throws Exception {
        clock.instant = Instant.parse("2026-10-26T05:00:00Z");
        var applied = settle(data(client.perform(post("/api/admin/contests/9/publish")).andExpect(status().isAccepted())));
        assertThat(applied.path("updatedAt").asText()).startsWith("2026-10-26T13:00");
    }

    @Test
    void endedContestStillAllowsTheProblemsPublicReleaseSwitch() throws Exception {
        published();
        clock.instant = Instant.parse("2026-10-27T07:00:00Z");
        var applied = update(Map.of("problemsPublic", true));
        assertThat(applied.path("problemsPublic").asBoolean()).isTrue();
        assertThat(applied.path("endAt").asText()).startsWith("2026-10-27T14:00");
    }

    @Test
    void createDefaultsProblemsPublicToFalseWhenOmitted() throws Exception {
        assertThat(create(draft()).path("problemsPublic").asBoolean()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void draftUpdateKeepsTheStoredReleaseSwitchWhenOmittedOrNull(boolean stored) throws Exception {
        db.update("UPDATE oj_contest SET problems_public=? WHERE id=9", stored);
        var request = draft();
        assertThat(update(request).path("problemsPublic").asBoolean()).isEqualTo(stored);
        request.put("problemsPublic", null);
        assertThat(update(request).path("problemsPublic").asBoolean()).isEqualTo(stored);
    }

    @Test
    void draftUpdateWritesExplicitProblemsPublicValue() throws Exception {
        var request = draft();
        request.put("problemsPublic", true);
        assertThat(update(request).path("problemsPublic").asBoolean()).isTrue();
    }

    @Test
    void draftUpdateKeepsStoredFreezeAtWhenOmitted() throws Exception {
        db.update("UPDATE oj_contest SET freeze_at='2026-10-27 13:00:00' WHERE id=9");
        assertThat(update(draft()).path("freezeAt").asText()).startsWith("2026-10-27T13:00");
    }

    @Test
    void draftUpdateWritesExplicitInRangeFreezeAt() throws Exception {
        var request = draft();
        request.put("freezeAt", "2026-10-27T13:30:00");
        assertThat(update(request).path("freezeAt").asText()).startsWith("2026-10-27T13:30");
    }

    @Test
    void publishedUpdateRejectsEarlierEndAt() throws Exception {
        published();
        client.perform(put("/api/admin/contests/9").contentType("application/json").content("{\"endAt\":\"2026-10-27T13:00:00\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("END_AT_NOT_EXTENDABLE"));
    }

    @Test
    void anExtensionThatFinishesAfterTheOriginalEndIsCompensated() throws Exception {
        published();
        var accepted = data(client.perform(put("/api/admin/contests/9").contentType("application/json")
                .content("{\"endAt\":\"2026-10-27T15:00:00\"}")).andExpect(status().isAccepted()));
        clock.instant = Instant.parse("2026-10-27T06:00:00Z");
        owner.available = true;
        client.perform(post("/api/admin/contests/9/operations/" + accepted.path("operation").path("operationId").asText() + "/resume"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("FAILED"))
                .andExpect(jsonPath("$.data.error").value("END_AT_NOT_EXTENDABLE"));
        client.perform(get("/api/admin/contests/9")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.endAt").value("2026-10-27T14:00:00"));
    }

    @Test
    void concurrentCommandsCannotOverwriteAPendingChange() throws Exception {
        client.perform(post("/api/admin/contests/9/publish")).andExpect(status().isAccepted());
        client.perform(put("/api/admin/contests/9").contentType("application/json").content(json.writeValueAsString(draft())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("CONTEST_OPERATION_IN_PROGRESS"));
    }

    @Test
    void anyTeacherCanUpdateAndCancelAContestCreatedByAnotherTeacher() throws Exception {
        published();
        AuthContext.bind(new CurrentUser(2L, "other-teacher", "Teacher Two", UserRole.TEACHER));
        assertThat(update(Map.of("title", "Changed by teacher two")).path("title").asText()).isEqualTo("Changed by teacher two");
        assertThat(settle(data(client.perform(post("/api/admin/contests/9/cancel")).andExpect(status().isAccepted())))
                .path("status").asText()).isEqualTo("CANCELLED");
    }

    @Test
    void endedContestStillRejectsEndAtExtension() throws Exception {
        published();
        clock.instant = Instant.parse("2026-10-27T07:00:00Z");
        client.perform(put("/api/admin/contests/9").contentType("application/json").content("{\"endAt\":\"2026-10-27T16:00:00\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("END_AT_NOT_EXTENDABLE"));
    }
}
