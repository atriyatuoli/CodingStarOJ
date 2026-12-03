package com.example.contest.domain;

import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemCatalogDirectory;
import com.example.common.problem.ProblemUseDirectory;
import com.example.common.web.auth.AuthContext;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.pojo.dto.ProblemPageViewerDTO;
import com.example.pojo.dto.ProblemUseCommand;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.*;
import com.example.contest.controller.ContestAdminController;
import com.example.contest.service.LeaderboardService;
import com.example.contest.service.impl.ContestServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real contest persistence, fixed identity/time, and a controlled external problem owner. */
@SpringBootTest(classes = ContestHttpFixture.Application.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:contest-operation;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.sql.init.mode=never", "mybatis-plus.mapper-locations=classpath*:mapper/*.xml"})
public abstract class ContestHttpFixture {
    @Autowired protected JdbcTemplate db;
    @Autowired protected ContestAdminController controller;
    @Autowired protected ProblemOwner owner;
    @Autowired protected CatalogOwner catalog;
    @Autowired protected tools.jackson.databind.ObjectMapper json;
    @Autowired protected MutableClock clock;
    @Autowired protected LocalContestFactsDirectory facts;
    @Autowired protected com.example.contest.service.ContestService service;
    protected MockMvc client;

    @BeforeEach
    protected void setUp() throws Exception {
        db.execute("DROP ALL OBJECTS");
        owner.available = false;
        owner.loseCommitReply = false;
        clock.instant = Instant.parse("2026-10-26T04:00:00Z");
        catalog.readinessAvailable = true;
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new ClassPathResource("contest-operation-schema.sql")).execute(db.getDataSource());
        String schema = new ClassPathResource("schema.sql").getContentAsString(StandardCharsets.UTF_8);
        for (String table : List.of("oj_contest", "oj_contest_problem", "oj_contest_registration")) {
            var definition = Pattern.compile("CREATE TABLE IF NOT EXISTS " + table + " \\([\\s\\S]*?ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;").matcher(schema);
            if (!definition.find()) throw new IllegalStateException("Missing fixture schema: " + table);
            db.execute(definition.group());
        }
        db.update("""
                INSERT INTO oj_contest (id,title,description,scoring_mode,status,start_at,end_at,
                  registration_start_at,registration_end_at,problems_public,created_by,created_at,updated_at)
                VALUES (9,'Practice','Statement','ICPC','DRAFT','2026-10-27 12:00:00','2026-10-27 14:00:00',
                  '2026-10-26 10:00:00','2026-10-27 13:00:00',false,1,'2026-10-26 12:00:00','2026-10-26 12:00:00')
                """);
        db.update("INSERT INTO oj_contest_problem (contest_id,problem_id,order_index,score,created_at,updated_at) VALUES (9,7,1,1,'2026-10-26 12:00:00','2026-10-26 12:00:00')");
        AuthContext.bind(new CurrentUser(1L,"teacher","Teacher", UserRole.TEACHER));
        client = MockMvcBuilders.standaloneSetup(controller,new ContestFactsController(facts),
                        new com.example.contest.controller.ContestController(service,
                                org.mockito.Mockito.mock(com.example.contest.service.ContestRegistrationService.class),
                                org.mockito.Mockito.mock(LeaderboardService.class), catalog, new CurrentUserAccess()))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach protected void clearIdentity() { AuthContext.clear(); }

    protected tools.jackson.databind.JsonNode data(org.springframework.test.web.servlet.ResultActions response) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsString()).path("data");
    }

    protected tools.jackson.databind.JsonNode settle(tools.jackson.databind.JsonNode accepted) throws Exception {
        owner.available = true;
        long contestId = accepted.path("contestId").asLong();
        String operationId = accepted.path("operation").path("operationId").asText();
        client.perform(post("/api/admin/contests/" + contestId + "/operations/" + operationId + "/resume"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("APPLIED"));
        return data(client.perform(get("/api/admin/contests/" + contestId)).andExpect(status().isOk()));
    }

    public static class CatalogOwner implements ProblemCatalogDirectory {
        public boolean readinessAvailable = true;
        public ProblemReadinessVO readiness(String key) {
            if (!readinessAvailable) throw new BusinessException(503,"PROBLEM_FACTS_UNAVAILABLE");
            return readinessById(key.equals("other") ? 8L : 7L);
        }
        public ProblemReadinessVO readinessById(Long id) {
            return new ProblemReadinessVO(new ProblemFactsVO(id,id==8 ? "other" : "sum",false,"PUBLISHED",List.of(Language.CPP17),true),true);
        }
        public ProblemReadinessVO checkForPublication(Long id) { return readinessById(id); }
        public List<ProblemCatalogEntryVO> summaries(Collection<Long> ids) {
            return ids.stream().map(id -> new ProblemCatalogEntryVO(id,id==8 ? "other" : "sum",id==8 ? "Other" : "Sum")).toList();
        }
        public ProblemDetailVO contestPage(String key, ProblemPageViewerDTO viewer) { throw new UnsupportedOperationException(); }
    }

    public static class ProblemOwner implements ProblemUseDirectory {
        public ProblemEvaluationBarrierVO evaluationBarrier(Long id) { return new ProblemEvaluationBarrierVO(0,0); }
        public boolean available;
        public boolean loseCommitReply;
        private ProblemUseReceipt result(ProblemUseCommand command, ProblemUseReceipt.Outcome outcome) {
            if (!available) throw new BusinessException(503,"PROBLEM_USE_UNAVAILABLE");
            return new ProblemUseReceipt(command.operationId(), command.version(), outcome, null);
        }
        public ProblemUseReceipt prepare(Long id, ProblemUseCommand command) { return result(command, ProblemUseReceipt.Outcome.PREPARED); }
        public ProblemUseReceipt commit(Long id, ProblemUseCommand command) {
            var receipt = result(command, ProblemUseReceipt.Outcome.COMMITTED);
            if (loseCommitReply) { loseCommitReply = false; throw new BusinessException(503,"PROBLEM_USE_UNAVAILABLE"); }
            return receipt;
        }
        public ProblemUseReceipt abort(Long id, ProblemUseCommand command) { return result(command, ProblemUseReceipt.Outcome.ABORTED); }
    }

    public static class MutableClock extends Clock {
        public Instant instant = Instant.parse("2026-10-26T04:00:00Z");
        public ZoneId getZone() { return ZoneId.of("Asia/Shanghai"); }
        public Clock withZone(ZoneId zone) { return Clock.fixed(instant,zone); }
        public Instant instant() { return instant; }
    }

    @Configuration(proxyBeanMethods = false)
    @org.springframework.boot.test.context.TestComponent
    @EnableAutoConfiguration
    @ComponentScan("com.example.contest.coordination.contest")
    @MapperScan("com.example.contest.mapper")
    @Import({ContestServiceImpl.class, ContestAdminController.class, ContestDetailPolicy.class,
            LocalContestFactsDirectory.class, CurrentUserAccess.class})
    public static class Application {
        @Bean MutableClock clock() { return new MutableClock(); }
        @Bean LeaderboardService leaderboard() { return org.mockito.Mockito.mock(LeaderboardService.class); }
        @Bean com.example.contest.leaderboard.LeaderboardProjectionCoordinator leaderboardProjection() {
            return org.mockito.Mockito.mock(com.example.contest.leaderboard.LeaderboardProjectionCoordinator.class);
        }
        @Bean ProblemOwner problemUses() { return new ProblemOwner(); }
        @Bean CatalogOwner catalog() { return new CatalogOwner(); }
    }
}
