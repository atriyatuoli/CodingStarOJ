package com.example.contest.leaderboard;

import com.example.contest.ContestApplication;
import com.example.pojo.submission.LeaderboardEvents;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Browser HTTP and external owner protocols, real contest-owned SQL. No submission tables exist. */
@SpringBootTest(classes=ContestApplication.class,properties={
        "spring.profiles.active=compatibility-test","spring.cloud.nacos.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:leaderboard-projection;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa","spring.datasource.password=","spring.datasource.driver-class-name=org.h2.Driver",
        "spring.sql.init.mode=never","spring.rabbitmq.dynamic=false","leaderboard.consumer-enabled=false",
        "contest.operations.relay-enabled=false","contest.rejudge.relay-enabled=false",
        "management.endpoint.health.group.readiness.include=readinessState",
        "submission-service.token=fixture-core-token","problem-service.token=fixture-core-token","user-service.token=fixture-core-token"})
@AutoConfigureMockMvc
class LeaderboardProjectionHttpTests {
    static final String EPOCH="2abda6f2-cfce-48da-b86f-c1d9fb0e8b5a";
    static final JsonMapper JSON=JsonMapper.builderWithJackson2Defaults().build();
    static volatile long sequence=2;
    static volatile long pending;
    static volatile boolean available=true;
    static final HttpServer OWNER=owner();
    @Autowired MockMvc client;
    @Autowired JdbcTemplate db;
    @Autowired LeaderboardMessageHandler messages;
    @Autowired LeaderboardProjectionStore projections;
    @Autowired LeaderboardRuntimeDiagnostics diagnostics;
    @Autowired com.example.contest.controller.ContestAdminController management;

    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        for(String prefix:List.of("submission-service","problem-service","user-service")) {
            registry.add(prefix+".base-url",()->"http://127.0.0.1:"+OWNER.getAddress().getPort());
            registry.add(prefix+".discovery-enabled",()->false);
        }
    }
    @AfterAll static void stop() { OWNER.stop(0); }

    @BeforeEach void setup() throws Exception {
        sequence=2; pending=0; available=true;
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new ClassPathResource("leaderboard-projection-schema.sql")).execute(db.getDataSource());
        for(String table:List.of("oj_leaderboard_projection","oj_leaderboard_inbox","oj_leaderboard_checkpoint","oj_leaderboard_rebuild")) db.update("DELETE FROM "+table);
        String schema=new ClassPathResource("schema.sql").getContentAsString(StandardCharsets.UTF_8);
        for(String name:List.of("oj_contest","oj_contest_problem","oj_contest_rejudge_outbox")) {
            var definition=Pattern.compile("CREATE TABLE IF NOT EXISTS "+name+" \\([\\s\\S]*?ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;").matcher(schema);
            if(!definition.find()) throw new IllegalStateException(name);
            db.execute(definition.group().replace(" CHARACTER SET ascii COLLATE ascii_bin",""));
            db.update("DELETE FROM "+name);
        }
        db.update("""
                INSERT INTO oj_contest(id,title,description,scoring_mode,status,start_at,end_at,
                registration_start_at,registration_end_at,problems_public,created_by,created_at,updated_at)
                VALUES(3,'Contest','Test','ICPC','PUBLISHED','2026-10-24 10:00:00','2026-10-24 11:00:00',
                '2026-10-23 10:00:00','2026-10-24 09:00:00',false,11,'2026-10-23 10:00:00','2026-10-23 10:00:00')
                """);
        db.update("INSERT INTO oj_contest_problem(contest_id,problem_id,order_index,score,created_at,updated_at) VALUES(3,7,1,100,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
    }

    @Test void diagnosticsKeepUnknownObservationsAndIgnoreStaleProgress() {
        assertThat(diagnostics.task("3").get("status")).isEqualTo("NOT_FOUND");
        messages.handle(event(1, 0, "QUEUED", "PENDING", true));
        var before = JSON.valueToTree(diagnostics.task("3")).path("projection");
        assertThat(before.path("source_sequence").isNull()).isTrue();
        assertThat(before.path("checked_at").isNull()).isTrue();
        assertThat(before.path("applied_sequence").asLong()).isEqualTo(1);
        var unverified = JSON.valueToTree(diagnostics.snapshot()).path("projection");
        assertThat(unverified.path("unverified").asLong()).isEqualTo(1);
        assertThat(unverified.path("oldestCheckAt").isNull()).isTrue();

        var progress = new LeaderboardEvents.Progress(1, 3L, EPOCH, 4, 2, 1,
                Instant.parse("2026-10-24T02:07:00Z"), true);
        projections.observed(progress, 1);
        assertThat(JSON.valueToTree(diagnostics.task("3")).at("/projection/source_sequence").isNull()).isTrue();
        projections.observed(progress, 0);
        projections.unavailable(3L);
        var summary = JSON.valueToTree(diagnostics.snapshot()).path("projection");
        assertThat(summary.path("observedLag").asLong()).isEqualTo(3);
        assertThat(summary.path("observedPending").asLong()).isEqualTo(1);
        assertThat(summary.path("syncErrors").asLong()).isEqualTo(1);
        assertThat(summary.path("oldestCheckAt").isNull()).isFalse();
    }

    @Test void duplicateEventIdOnAnotherSequenceRollsBackTheFactAndCheckpoint() {
        var first = JSON.readValue(event(1, 0, "QUEUED", "PENDING", true), LeaderboardEvents.Event.class);
        var second = JSON.readValue(event(2, 0, "FINISHED", "ACCEPTED", false), LeaderboardEvents.Event.class);
        assertThat(messages.apply(first, 0L)).isTrue();
        var duplicate = new LeaderboardEvents.Event(1, first.eventId(), 3L, EPOCH, 2,
                second.fact(), second.occurredAt());
        assertThatThrownBy(() -> messages.apply(duplicate, 0L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasCauseInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThat(projections.cursor(3L).applied()).isEqualTo(1);
        assertThat(db.queryForObject("SELECT status FROM oj_leaderboard_projection", String.class)).isEqualTo("QUEUED");
        assertThat(messages.apply(second, 1L)).isFalse();
        assertThat(messages.apply(second, 0L)).isTrue();
        assertThat(projections.cursor(3L).applied()).isEqualTo(2);
    }

    @Test void anEndedContestCannotBeFinalBeforeItsDurableEventsHaveArrived() throws Exception {
        client.perform(get("/api/contests/3/leaderboard"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.stable").value(false))
                .andExpect(jsonPath("$.data.synchronizing").value(true))
                .andExpect(jsonPath("$.data.sync.status").value("CATCHING_UP"))
                .andExpect(jsonPath("$.data.sync.appliedSequence").value(0))
                .andExpect(jsonPath("$.data.sync.sourceSequence").value(2));
    }

    @Test void lateOldRoundsAndRedeliveryCannotRestoreAnObsoleteAcceptedResultOrSkipAGap() throws Exception {
        sequence=4;
        messages.handle(event(4,1,"FINISHED","WRONG_ANSWER",false));
        messages.handle(event(4,1,"FINISHED","WRONG_ANSWER",false));
        messages.handle(event(2,0,"FINISHED","ACCEPTED",false));
        messages.handle(event(1,0,"QUEUED","PENDING",true));
        client.perform(get("/api/contests/3/leaderboard"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.stable").value(false))
                .andExpect(jsonPath("$.data.sync.appliedSequence").value(2))
                .andExpect(jsonPath("$.data.entries[0].solvedCount").value(0));
        messages.handle(event(3,1,"QUEUED","PENDING",true));
        client.perform(get("/api/contests/3/leaderboard"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.stable").value(true))
                .andExpect(jsonPath("$.data.sync.status").value("UP_TO_DATE"))
                .andExpect(jsonPath("$.data.sync.appliedSequence").value(4))
                .andExpect(jsonPath("$.data.entries.length()").value(1))
                .andExpect(jsonPath("$.data.entries[0].solvedCount").value(0))
                .andExpect(jsonPath("$.data.entries[0].userId").doesNotExist());
        available=false;
        client.perform(get("/api/contests/3/leaderboard"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.stable").value(false))
                .andExpect(jsonPath("$.data.sync.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.entries.length()").value(1));
    }

    static byte[] event(long sequence,long round,String status,String verdict,boolean pending) {
        var fact=new com.example.pojo.submission.SubmissionFacts.Summary(101L,11L,7L,3L,status,verdict,null,round,
                java.time.LocalDateTime.of(2026,10,24,10,5),pending);
        return JSON.writeValueAsBytes(new com.example.pojo.submission.LeaderboardEvents.Event(1,
                java.util.UUID.nameUUIDFromBytes(("event-"+sequence).getBytes(StandardCharsets.UTF_8)).toString(),
                3L,EPOCH,sequence,fact,java.time.Instant.parse("2026-10-24T02:06:00Z")));
    }

    @Test void aTeacherRebuildIsIdempotentAndCannotDeclareTheEmptyRebuildingProjectionFinal() throws Exception {
        messages.handle(event(1,0,"QUEUED","PENDING",true));
        messages.handle(event(2,0,"FINISHED","ACCEPTED",false));
        var admin=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(management)
                .setControllerAdvice(new com.example.common.web.exception.GlobalExceptionHandler()).build();
        String request="{\"requestId\":\"5a6a6d3b-af75-4a84-a305-ec0dd8791d65\",\"expectedGeneration\":0}";
        com.example.common.web.auth.AuthContext.bind(new com.example.common.web.auth.CurrentUser(11L,"teacher","Teacher",com.example.pojo.enums.UserRole.TEACHER));
        try {
            for(int i=0;i<2;i++) admin.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/admin/contests/3/leaderboard/rebuild")
                            .contentType("application/json").content(request))
                    .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.generation").value(1))
                    .andExpect(jsonPath("$.data.targetSequence").value(2));
            admin.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/admin/contests/3/leaderboard/rebuild")
                            .contentType("application/json").content(request.replace("\"expectedGeneration\":0","\"expectedGeneration\":12")))
                    .andExpect(status().isConflict());
            String second="{\"requestId\":\"e6d8364a-ab4c-4eb9-b0e4-06fe7245484d\",\"expectedGeneration\":1}";
            admin.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/admin/contests/3/leaderboard/rebuild")
                            .contentType("application/json").content(second))
                    .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.generation").value(2));
            admin.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/admin/contests/3/leaderboard/rebuild")
                            .contentType("application/json").content(request))
                    .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.generation").value(1));
            admin.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/admin/contests/3/leaderboard/rebuild")
                            .contentType("application/json").content(request.replace("\"expectedGeneration\":0","\"expectedGeneration\":2")))
                    .andExpect(status().isConflict());
            client.perform(get("/api/contests/3/leaderboard"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.stable").value(false))
                    .andExpect(jsonPath("$.data.sync.status").value("REBUILDING"))
                    .andExpect(jsonPath("$.data.entries.length()").value(0));
        } finally { com.example.common.web.auth.AuthContext.clear(); }
    }

    static HttpServer owner() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange->{
                String path=exchange.getRequestURI().getPath();
                Object data=Map.of("sequence",0,"pending",0);
                int status=200;
                if(path.endsWith("/leaderboard/progress")) {
                    if(!available) status=503;
                    data=Map.of("schemaVersion",1,"contestId",3,"epoch",EPOCH,"sequence",sequence,
                            "totalSubmissions",1,"pendingCount",pending,"observedAt","2026-10-28T00:00:00Z","complete",true);
                } else if(path.contains("profiles")) {
                    data=Map.of("profiles",List.of(Map.of("userId",11,"nickname","Student")),"missingUserIds",List.of());
                } else if(path.endsWith("/facts/contest")) {
                    var query=JSON.readTree(exchange.getRequestBody().readAllBytes());
                    data=Map.ofEntries(Map.entry("schemaVersion",1),Map.entry("contestId",3),
                            Map.entry("startAt",query.path("startAt").asText()),Map.entry("endAt",query.path("endAt").asText()),
                            Map.entry("version",EPOCH),Map.entry("observedAt","2026-10-28T00:00:00Z"),Map.entry("offset",0),
                            Map.entry("nextOffset",0),Map.entry("totalRows",0),Map.entry("pendingCount",0),Map.entry("complete",true),Map.entry("rows",List.of()));
                }
                byte[] bytes=JSON.writeValueAsBytes(Map.of("code",status,"data",data));
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(status,bytes.length);
                try(var output=exchange.getResponseBody()) { output.write(bytes); }
            });
            server.start(); return server;
        } catch(java.io.IOException ex) { throw new ExceptionInInitializerError(ex); }
    }
}
