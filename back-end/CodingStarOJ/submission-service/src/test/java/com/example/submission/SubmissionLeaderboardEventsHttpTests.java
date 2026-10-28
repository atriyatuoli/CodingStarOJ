package com.example.submission;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Authenticated owner HTTP boundary, real owned SQL and transactions. */
@SpringBootTest(classes = SubmissionApplication.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:submission-leaderboard-events;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.sql.init.mode=never", "spring.rabbitmq.dynamic=false",
        "management.endpoint.health.group.readiness.include=readinessState",
        "judge.dispatch.publisher-enabled=false", "judge.dispatch.consumer-enabled=false", "judge.dispatch.worker-enabled=false",
        "service.internal.caller-tokens.oj-core=fixture-core-token",
        "service.internal.caller-tokens.oj-contest=fixture-contest-token"})
@AutoConfigureMockMvc
class SubmissionLeaderboardEventsHttpTests {
    @Autowired private MockMvc client;
    @Autowired private DataSource dataSource;

    @BeforeEach
    void initializeOwnedTables() {
        new ResourceDatabasePopulator(new ClassPathResource("owned-schema.sql"),
                new ClassPathResource("leaderboard-events-schema.sql")).execute(dataSource);
        var database = new JdbcTemplate(dataSource);
        for (String table : java.util.List.of("oj_leaderboard_event", "oj_leaderboard_stream", "oj_submission")) {
            database.update("DELETE FROM " + table);
        }
    }

    @Test
    void anEmptyContestHasExplicitAuthoritativeProgressRatherThanMissingSyncEvidence() throws Exception {
        client.perform(post("/internal/v1/submissions/leaderboard/progress")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"contestId":3,"startAt":"2026-10-28T12:00:00","endAt":"2026-10-28T13:00:00"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.schemaVersion").value(1))
                .andExpect(jsonPath("$.data.contestId").value(3))
                .andExpect(jsonPath("$.data.sequence").value(0))
                .andExpect(jsonPath("$.data.totalSubmissions").value(0))
                .andExpect(jsonPath("$.data.pendingCount").value(0))
                .andExpect(jsonPath("$.data.complete").value(true));
    }

    @Test
    void theIndependentContestOwnerCanReadAuthoritativeProgress() throws Exception {
        client.perform(post("/internal/v1/submissions/leaderboard/progress")
                        .header("X-Internal-Caller", "oj-contest").header("X-Internal-Token", "fixture-contest-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"contestId":3,"startAt":"2026-10-28T12:00:00","endAt":"2026-10-28T13:00:00"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.complete").value(true));
    }

    @Test
    void aChangedTerminalStatusCannotKeepAnOlderFactMarkedComplete() throws Exception {
        var database = new JdbcTemplate(dataSource);
        database.update("""
                INSERT INTO oj_submission(id,user_id,problem_id,problem_key,language,source_code,status,verdict,
                    contest_id,rejudge_round,created_at)
                VALUES(101,11,7,'a-plus-b','CPP17','fixture-source','FAILED','SYSTEM_ERROR',3,0,'2026-10-28 12:30:00')
                """);
        database.update("""
                INSERT INTO oj_leaderboard_stream(contest_id,epoch,last_sequence)
                VALUES(3,'00000000-0000-0000-0000-000000000003',1)
                """);
        database.update("""
                INSERT INTO oj_leaderboard_event(contest_id,sequence_no,event_id,epoch,submission_id,user_id,problem_id,
                    evaluation_round,status,verdict,created_at,evaluation_pending,occurred_at,next_publish_at)
                VALUES(3,1,'00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000003',
                    101,11,7,0,'FAILED','SYSTEM_ERROR','2026-10-28 12:30:00',0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """);
        assertComplete(true);
        // Both statuses start with F: binary casts must compare the complete enum, including on H2.
        database.update("UPDATE oj_leaderboard_event SET status='FINISHED' WHERE submission_id=101");
        assertComplete(false);
    }

    private void assertComplete(boolean expected) throws Exception {
        client.perform(post("/internal/v1/submissions/leaderboard/progress")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"contestId":3,"startAt":"2026-10-28T12:00:00","endAt":"2026-10-28T13:00:00"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.complete").value(expected));
    }
}
