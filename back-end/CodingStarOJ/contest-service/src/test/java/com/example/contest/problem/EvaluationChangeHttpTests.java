package com.example.contest.problem;

import com.example.problem.domain.LocalProblemCatalogDirectory;
import com.example.problem.domain.LocalProblemEvaluationDirectory;

import com.example.common.contest.ContestFactsDirectory;
import com.example.common.contest.ContestRejudgeDirectory;
import com.example.common.exception.BusinessException;
import com.example.common.web.auth.AuthContext;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.dto.ContestAdmissionDTO;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ContestAdmissionVO;
import com.example.pojo.vo.ContestScoringContextVO;
import com.example.problem.controller.ProblemTestCaseAdminController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Management HTTP, real owned SQL/transactions, fixed identity/time, controlled external owners. */
@SpringBootTest(classes=EvaluationChangeHttpTests.Application.class,properties={
        "spring.profiles.active=compatibility-test","spring.cloud.nacos.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:problem-evaluation-change;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.username=sa","spring.datasource.password=",
        "spring.sql.init.mode=never","mybatis-plus.mapper-locations=classpath*:mapper/*.xml"})
class EvaluationChangeHttpTests {
    @Autowired JdbcTemplate db;
    @Autowired LocalProblemEvaluationDirectory evaluations;
    @Autowired ProblemTestCaseAdminController cases;
    @Autowired Participants participants;
    @Autowired tools.jackson.databind.ObjectMapper json;
    MockMvc client;

    @BeforeEach void setup() throws Exception {
        db.execute("DROP ALL OBJECTS");
        String schema=new ClassPathResource("schema.sql").getContentAsString(StandardCharsets.UTF_8);
        for (String name:List.of("oj_problem","oj_problem_solution","oj_test_case","oj_problem_evaluation","oj_ai_test_generation","oj_ai_test_input_candidate","oj_ai_generation_call",
                "oj_knowledge_tag","oj_problem_tag","oj_problem_favorite","oj_contest","oj_contest_problem","oj_contest_rejudge_outbox")) {
            var definition=Pattern.compile("CREATE TABLE IF NOT EXISTS "+name+" \\([\\s\\S]*?ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;").matcher(schema);
            if (!definition.find()) throw new IllegalStateException("Missing fixture: "+name);
            db.execute(definition.group().replace(" CHARACTER SET ascii COLLATE ascii_bin",""));
        }
        new ResourceDatabasePopulator(new ClassPathResource("problem-use-schema.sql"),
                new ClassPathResource("problem-evaluation-change-schema.sql"),new ClassPathResource("leaderboard-projection-schema.sql"),
                new ClassPathResource("ai-task-schema.sql")).execute(db.getDataSource());
        db.update("""
                INSERT INTO oj_problem (id,problem_key,title,description,input_description,output_description,
                sample_input,sample_output,constraints_text,time_limit_ms,memory_limit_mb,supported_languages,
                archived,publication_status,next_case_index,created_at,updated_at)
                VALUES (7,'sum','Sum','Statement','Input','Output','1 2','3','Small integers',1000,256,'CPP17',false,'PUBLISHED',3,
                '2026-10-26 12:00:00','2026-10-26 12:00:00')
                """);
        db.update("""
                INSERT INTO oj_problem_solution(id,problem_id,language,source_code,version,active,created_at,updated_at)
                VALUES(1,7,'CPP17','sum',1,true,'2026-10-26 12:00:00','2026-10-26 12:00:00')
                """);
        db.update("""
                INSERT INTO oj_test_case(id,problem_id,case_index,input_data,expected_output,sample,created_at)
                VALUES(1,7,1,'1 2','3',true,'2026-10-26 12:00:00'),(2,7,2,'2 3','5',false,'2026-10-26 12:00:00')
                """);
        db.update("""
                INSERT INTO oj_problem_contest_use(contest_id,problem_id,operation_id,state,contest_status,end_at,problems_public)
                VALUES(3,7,'legacy-3','ACTIVE','PUBLISHED','2026-11-01 12:00:00',false),
                (4,7,'legacy-4','ACTIVE','DRAFT','2026-11-01 12:00:00',false)
                """);
        participants.available=false;
        participants.judged=false;
        participants.scopeIds=List.of(3L,4L);
        AuthContext.bind(new CurrentUser(11L,"teacher","Teacher",UserRole.TEACHER));
        client=MockMvcBuilders.standaloneSetup(cases,changesController,solutionsController,aiController,problemController,
                new com.example.problem.domain.use.ProblemUseController(uses),
                new com.example.contest.controller.ContestController(null,null,leaderboards,null,null))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private org.springframework.test.web.servlet.ResultActions verifyRequest(
            org.springframework.test.web.servlet.RequestBuilder requestBuilder) throws Exception {
        var pending = client.perform(requestBuilder).andExpect(request().asyncStarted()).andReturn();
        pending.getAsyncResult(10000);
        return client.perform(asyncDispatch(pending));
    }

    @AfterEach void clearIdentity() { AuthContext.clear(); }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"C17,problem-c17-backfill.sql", "PYTHON3,problem-python3-backfill.sql"})
    void languageUpgradeKeepsTheVerifiedReferenceAndPreservesThePreviousSnapshot(String language, String migrationFile) throws Exception {
        db.update("UPDATE oj_problem SET supported_languages='JAVA21,CPP17' WHERE id=7");
        var original = evaluations.capture("sum");
        var migration = new ClassPathResource(migrationFile).getContentAsString(StandardCharsets.UTF_8);
        assertThat(db.update(migration)).isOne();
        assertThat(db.update(migration)).isZero();

        var upgraded = evaluations.capture("sum");
        assertThat(upgraded.data().problem().supportedLanguages())
                .extracting(Enum::name).containsExactly("JAVA21", "CPP17", language);
        assertThat(upgraded.data().problem().referenceSolutionReady()).isTrue();
        assertThat(upgraded.data().referenceSolutions())
                .containsExactly(new com.example.pojo.vo.ProblemEvaluationDataVO.ReferenceVersion(1L, "CPP17", 1));
        assertThat(upgraded.data().cases()).isEqualTo(original.data().cases());
        assertThat(upgraded.evaluationVersion()).isNotEqualTo(original.evaluationVersion());
        assertThat(evaluations.getEvaluation(original.evaluationVersion()).data()).isEqualTo(original.data());
    }

    @Test void deletionIsDurablyAcceptedBeforeAnUnavailableParticipantAndKeepsTheEffectiveCases() throws Exception {
        client.perform(delete("/api/admin/problems/sum/test-cases/2")
                        .header("Idempotency-Key","00000000-0000-0000-0000-000000000017"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.effective").value(false));
        client.perform(get("/api/admin/problems/sum/test-cases"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
    }

    @Test void aPendingChangeCanBeQueriedAndResumedAfterTheParticipantsRecover() throws Exception {
        String accepted=client.perform(delete("/api/admin/problems/sum/test-cases/2"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id=json.readTree(accepted).path("data").path("operationId").asText();
        String path="/api/admin/problems/sum/evaluation-changes/"+id;
        client.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.data.effective").value(false));
        participants.available=true;
        for (int step=0;step<16;step++) {
            String body=client.perform(post(path+"/resume")).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            if (json.readTree(body).path("data").path("state").asText().equals("APPLIED")) break;
        }
        client.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("APPLIED"))
                .andExpect(jsonPath("$.data.effective").value(true)).andExpect(jsonPath("$.data.rejudgeComplete").value(false));
        client.perform(get("/api/admin/problems/sum/test-cases"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test void anUnconfirmedEvaluationChangeKeepsNewContestUseReservationsOut() throws Exception {
        client.perform(delete("/api/admin/problems/sum/test-cases/2")).andExpect(status().isAccepted());
        client.perform(post("/internal/v1/problem-uses/9/prepare").header("X-Internal-Caller","oj-contest")
                        .contentType("application/json").content("""
                                {"operationId":"00000000-0000-0000-0000-000000000019","version":9,
                                "contestStatus":"PUBLISHED","endAt":"2026-11-01T12:00:00","requirement":"PUBLISHABLE",
                                "problemsPublic":false,"problemIds":[7]}
                                """))
                .andExpect(status().isConflict());
    }

    @Test void manualAdditionKeepsItsAuthoredAnswerPendingAndBecomesEffectiveAfterRecovery() throws Exception {
        String accepted=verifyRequest(post("/api/admin/problems/sum/test-cases").contentType("application/json")
                        .content("{\"inputData\":\"3 4\",\"expectedOutput\":\"7\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.caseIndex").value(3))
                .andExpect(jsonPath("$.data.expectedOutput").value("7"))
                .andExpect(jsonPath("$.data.operation.effective").value(false))
                .andReturn().getResponse().getContentAsString();
        client.perform(get("/api/admin/problems/sum/test-cases")).andExpect(jsonPath("$.data.length()").value(2));
        participants.available=true;
        String id=json.readTree(accepted).path("data").path("operation").path("operationId").asText();
        for (int step=0;step<16;step++) client.perform(post("/api/admin/problems/sum/evaluation-changes/"+id+"/resume")).andExpect(status().isOk());
        client.perform(get("/api/admin/problems/sum/test-cases")).andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[2].caseIndex").value(3)).andExpect(jsonPath("$.data[2].expectedOutput").value("7"));
    }

    @Test void draftSavesAuthoredInputAndOutputWithoutReferenceSolution() throws Exception {
        db.update("DELETE FROM oj_problem_contest_use WHERE problem_id=7");
        db.update("UPDATE oj_problem SET publication_status='DRAFT' WHERE id=7");
        db.update("UPDATE oj_problem_solution SET active=false WHERE problem_id=7");

        verifyRequest(post("/api/admin/problems/sum/test-cases").contentType("application/json")
                .content("{\"inputData\":\"3 4\",\"expectedOutput\":\"7\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.operation.effective").value(true))
                .andExpect(jsonPath("$.data.expectedOutput").value("7"));
        client.perform(get("/api/admin/problems/sum/test-cases"))
                .andExpect(jsonPath("$.data[2].expectedOutput").value("7"));
    }

    @Test void anUnreferencedLibraryChangeRemainsEffectiveWithoutContactingUnavailableOwners() throws Exception {
        db.execute("DELETE FROM oj_problem_contest_use");
        client.perform(delete("/api/admin/problems/sum/test-cases/2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.effective").value(true))
                .andExpect(jsonPath("$.data.rejudgeComplete").value(true));
        client.perform(get("/api/admin/problems/sum/test-cases"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test void editingAHiddenCaseKeepsTheEffectiveInputUntilItsNewRoundIsAccepted() throws Exception {
        String accepted=verifyRequest(put("/api/admin/problems/sum/test-cases/2").contentType("application/json")
                        .content("{\"inputData\":\"4 5\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.expectedOutput").value("9"))
                .andExpect(jsonPath("$.data.operation.effective").value(false))
                .andReturn().getResponse().getContentAsString();
        client.perform(get("/api/admin/problems/sum/test-cases")).andExpect(jsonPath("$.data[1].inputData").value("2 3"));
        participants.available=true;
        String id=json.readTree(accepted).path("data").path("operation").path("operationId").asText();
        for (int step=0;step<16;step++) client.perform(post("/api/admin/problems/sum/evaluation-changes/"+id+"/resume")).andExpect(status().isOk());
        client.perform(get("/api/admin/problems/sum/test-cases")).andExpect(jsonPath("$.data[1].inputData").value("4 5"))
                .andExpect(jsonPath("$.data[1].expectedOutput").value("9"));
    }

    @Test void verifiedReferenceActivationWaitsForAllAffectedRoundsWithoutDisablingTheCurrentReference() throws Exception {
        String accepted=verifyRequest(post("/api/problems/sum/solutions").contentType("application/json")
                        .content("{\"language\":\"CPP17\",\"sourceCode\":\"sum-v2\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.active").value(false))
                .andExpect(jsonPath("$.data.operation.effective").value(false))
                .andReturn().getResponse().getContentAsString();
        client.perform(get("/api/problems/sum/solutions")).andExpect(jsonPath("$.data[0].active").value(false))
                .andExpect(jsonPath("$.data[1].version").value(1)).andExpect(jsonPath("$.data[1].active").value(true));
        participants.available=true;
        String id=json.readTree(accepted).path("data").path("operation").path("operationId").asText();
        for (int step=0;step<16;step++) client.perform(post("/api/admin/problems/sum/evaluation-changes/"+id+"/resume")).andExpect(status().isOk());
        client.perform(get("/api/problems/sum/solutions")).andExpect(jsonPath("$.data[0].version").value(2))
                .andExpect(jsonPath("$.data[0].active").value(true)).andExpect(jsonPath("$.data[1].active").value(false));
    }

    @Test void reviewedAiCandidatesRemainUnpromotedUntilTheCoordinatedVersionBecomesEffective() throws Exception {
        String problemHash=cn.hutool.crypto.digest.DigestUtil.sha256Hex("sum|Sum|Statement|Input|Output|Small integers|1 2|3|2026-10-26T12:00");
        db.update("""
                INSERT INTO oj_ai_test_generation(id,problem_id,problem_key,user_id,status,requested_count,strategy,categories,
                request_hash,problem_version_hash,created_at) VALUES('gen17',7,'sum',11,'SUCCEEDED',1,'BALANCED','[]','fixture',?,'2026-10-26 12:00:00')
                """,problemHash);
        String oracleHash=cn.hutool.crypto.digest.DigestUtil.sha256Hex("CPP17:1:"+cn.hutool.crypto.digest.DigestUtil.sha256Hex("sum")+"|");
        db.update("""
                INSERT INTO oj_ai_test_input_candidate(id,generation_id,candidate_index,category,input_data,explanation,covered_risks,
                validation_status,expected_output,oracle_fingerprint,created_at)
                VALUES('candidate17','gen17',1,'BOUNDARY','8 9','boundary','[]','READY','17',?,'2026-10-26 12:00:00')
                """,oracleHash);
        String accepted=client.perform(post("/api/test-case-generations/gen17/promote").contentType("application/json")
                        .content("{\"operationId\":\"00000000-0000-0000-0000-000000000075\",\"candidateIds\":[\"candidate17\"],\"confirmReviewed\":true}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.promotedCount").value(0))
                .andExpect(jsonPath("$.data.caseIndexes[0]").value(3))
                .andReturn().getResponse().getContentAsString();
        client.perform(post("/api/test-case-generations/gen17/promote").contentType("application/json")
                        .content("{\"operationId\":\"00000000-0000-0000-0000-000000000075\",\"candidateIds\":[\"candidate17\"],\"confirmReviewed\":true}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.caseIndexes[0]").value(3));
        client.perform(get("/api/test-case-generations/gen17")).andExpect(jsonPath("$.data.candidates[0].promoted").value(false));
        client.perform(get("/api/admin/problems/sum/test-cases")).andExpect(jsonPath("$.data.length()").value(2));
        participants.available=true;
        String id=json.readTree(accepted).path("data").path("operation").path("operationId").asText();
        for (int step=0;step<16;step++) client.perform(post("/api/admin/problems/sum/evaluation-changes/"+id+"/resume")).andExpect(status().isOk());
        client.perform(get("/api/test-case-generations/gen17")).andExpect(jsonPath("$.data.candidates[0].promoted").value(true))
                .andExpect(jsonPath("$.data.candidates[0].promotedCaseIndex").value(3));
        client.perform(get("/api/admin/problems/sum/test-cases")).andExpect(jsonPath("$.data[2].expectedOutput").value("17"));
        client.perform(post("/api/test-case-generations/gen17/promote").contentType("application/json")
                        .content("{\"operationId\":\"00000000-0000-0000-0000-000000000075\",\"candidateIds\":[\"candidate17\"],\"confirmReviewed\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.promotedCount").value(1));
    }

    @Test void theAffectedScopeIsFrozenAtAcceptanceEvenWhenContestsEndBeforeRecovery() throws Exception {
        String accepted=client.perform(delete("/api/admin/problems/sum/test-cases/2"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        participants.available=true;
        participants.scopeIds=List.of(); // The external unfinished-contest list changed during the outage.
        String id=json.readTree(accepted).path("data").path("operationId").asText();
        for (int step=0;step<16;step++) client.perform(post("/api/admin/problems/sum/evaluation-changes/"+id+"/resume")).andExpect(status().isOk());
        client.perform(get("/api/admin/problems/sum/evaluation-changes/"+id)).andExpect(jsonPath("$.data.state").value("APPLIED"))
                .andExpect(jsonPath("$.data.total").value(2)).andExpect(jsonPath("$.data.pending").value(2));
    }

    @Test void retryingADeletionReturnsItsOriginalOperationBeforeAndAfterEffectAndRejectsKeyReuse() throws Exception {
        String key="00000000-0000-0000-0000-000000000071";
        String path="/api/admin/problems/sum/test-cases/2";
        client.perform(delete(path).header("Idempotency-Key",key)).andExpect(status().isAccepted());
        client.perform(delete(path).header("Idempotency-Key",key)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.operationId").value(key));
        participants.available=true;
        for (int step=0;step<16;step++) client.perform(post("/api/admin/problems/sum/evaluation-changes/"+key+"/resume")).andExpect(status().isOk());
        client.perform(delete(path).header("Idempotency-Key",key)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operationId").value(key)).andExpect(jsonPath("$.data.effective").value(true));
        client.perform(delete("/api/admin/problems/sum/test-cases/1").header("Idempotency-Key",key)).andExpect(status().isConflict());
        AuthContext.bind(new CurrentUser(12L,"other","Other teacher",UserRole.TEACHER));
        client.perform(delete(path).header("Idempotency-Key",key)).andExpect(status().isConflict());
    }

    @Test void retryingAnAdditionReturnsTheReservedIndexAndNeverAddsTheInputTwice() throws Exception {
        String key="00000000-0000-0000-0000-000000000072";
        String body="{\"operationId\":\""+key+"\",\"inputData\":\"3 4\"}";
        verifyRequest(post("/api/admin/problems/sum/test-cases").contentType("application/json").content(body))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.caseIndex").value(3));
        verifyRequest(post("/api/admin/problems/sum/test-cases").contentType("application/json").content(body))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.caseIndex").value(3))
                .andExpect(jsonPath("$.data.operation.operationId").value(key));
        participants.available=true;
        for (int step=0;step<16;step++) client.perform(post("/api/admin/problems/sum/evaluation-changes/"+key+"/resume")).andExpect(status().isOk());
        verifyRequest(post("/api/admin/problems/sum/test-cases").contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.caseIndex").value(3))
                .andExpect(jsonPath("$.data.operation.effective").value(true));
        client.perform(get("/api/admin/problems/sum/test-cases")).andExpect(jsonPath("$.data.length()").value(3));
        verifyRequest(post("/api/admin/problems/sum/test-cases").contentType("application/json")
                        .content(body.replace("3 4","5 6"))).andExpect(status().isConflict());
    }

    @Test void retryingAnEditOrReferenceActivationReusesItsPendingVersion() throws Exception {
        String editKey="00000000-0000-0000-0000-000000000073";
        String edit="{\"operationId\":\""+editKey+"\",\"inputData\":\"4 5\"}";
        for (int retry=0;retry<2;retry++) verifyRequest(put("/api/admin/problems/sum/test-cases/2").contentType("application/json").content(edit))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.operation.operationId").value(editKey));
        participants.available=true;
        for (int step=0;step<16;step++) client.perform(post("/api/admin/problems/sum/evaluation-changes/"+editKey+"/resume")).andExpect(status().isOk());
        String solutionKey="00000000-0000-0000-0000-000000000074";
        String solution="{\"operationId\":\""+solutionKey+"\",\"language\":\"CPP17\",\"sourceCode\":\"sum-v2\"}";
        for (int retry=0;retry<2;retry++) verifyRequest(post("/api/problems/sum/solutions")
                        .contentType("application/json").content(solution))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.version").value(2))
                .andExpect(jsonPath("$.data.operation.operationId").value(solutionKey));
        client.perform(get("/api/problems/sum/solutions")).andExpect(jsonPath("$.data.length()").value(2));
    }

    @Test void failedMetadataReadRollsBackTeacherEdit() throws Exception {
        db.execute("DROP TABLE oj_problem_tag");
        client.perform(put("/api/admin/problems/sum").contentType("application/json").content("""
                {"title":"Edited","description":"Changed","inputDescription":"Input","outputDescription":"Output",
                "constraints":"Small integers","sampleInput":"1 2","sampleOutput":"3","timeLimitMs":1000,"memoryLimitMb":256,
                "supportedLanguages":["CPP17"]}
                """)).andExpect(status().isInternalServerError());
        assertThat(db.queryForObject(
                "SELECT title FROM oj_problem WHERE id=7", String.class)).isEqualTo("Sum");
    }

    @Test void statementOnlyEditsRemainAllowedWhileContestUseProtectsTheSamplesAndLimits() throws Exception {
        String text="""
                {"title":"Sum","description":"Clarified statement","inputDescription":"Input","outputDescription":"Output",
                "constraints":"Small integers","sampleInput":"1 2","sampleOutput":"3","timeLimitMs":1000,"memoryLimitMb":256,
                "supportedLanguages":["CPP17"]}
                """;
        client.perform(put("/api/admin/problems/sum").contentType("application/json").content(text))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.description").value("Clarified statement"))
                .andExpect(jsonPath("$.data.referenceReady").value(true));
        client.perform(put("/api/admin/problems/sum").contentType("application/json").content(text.replace("1000","2000")))
                .andExpect(status().isConflict());
        client.perform(put("/api/admin/problems/sum").contentType("application/json").content(text.replace("1 2","3 4")))
                .andExpect(status().isConflict());
    }

    @Test void anEndedLeaderboardCannotBeFinalWhileAnAcceptedEvaluationChangeHasNotReachedTheSubmissionOwner() throws Exception {
        db.update("""
                INSERT INTO oj_contest(id,title,description,scoring_mode,status,start_at,end_at,
                registration_start_at,registration_end_at,problems_public,created_by,created_at,updated_at)
                VALUES(3,'Contest','Test','ICPC','PUBLISHED','2026-10-26 10:00:00','2026-11-01 12:00:00',
                '2026-10-25 10:00:00','2026-10-26 11:00:00',false,11,'2026-10-25 10:00:00','2026-10-25 10:00:00')
                """);
        db.update("INSERT INTO oj_contest_problem(contest_id,problem_id,order_index,score,created_at,updated_at) VALUES(3,7,1,100,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        String accepted=client.perform(delete("/api/admin/problems/sum/test-cases/2"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id=json.readTree(accepted).path("data").path("operationId").asText();
        db.update("UPDATE oj_contest SET end_at='2026-10-26 11:59:59' WHERE id=3");
        client.perform(get("/api/contests/3/leaderboard"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.stable").value(false))
                .andExpect(jsonPath("$.data.synchronizing").value(true));
        participants.available=true;
        for (int step=0;step<16;step++) client.perform(post("/api/admin/problems/sum/evaluation-changes/"+id+"/resume")).andExpect(status().isOk());
        client.perform(get("/api/contests/3/leaderboard"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.stable").value(false));
        participants.judged=true;
        client.perform(get("/api/contests/3/leaderboard"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.stable").value(true))
                .andExpect(jsonPath("$.data.synchronizing").value(false));
    }

    @Autowired com.example.problem.controller.ProblemEvaluationChangeController changesController;
    @Autowired com.example.problem.controller.ProblemSolutionController solutionsController;
    @Autowired com.example.problem.controller.AiTestGenerationController aiController;
    @Autowired com.example.problem.controller.ProblemAdminController problemController;
    @Autowired com.example.problem.domain.use.LocalProblemUseDirectory uses;
    @Autowired com.example.contest.service.LeaderboardService leaderboards;

    static class Participants implements ContestFactsDirectory,ContestRejudgeDirectory,
            com.example.common.submission.SubmissionEvaluationChangesDirectory,com.example.common.submission.SubmissionFactsDirectory,
            com.example.common.submission.SubmissionLeaderboardEventsDirectory {
        boolean available;
        boolean judged;
        List<Long> scopeIds=List.of(3L,4L);
        private void requireAvailable() { if (!available) throw new BusinessException(503,"EXTERNAL_FIXTURE_UNAVAILABLE"); }
        public ContestAdmissionVO admit(Long id,ContestAdmissionDTO query) { throw new UnsupportedOperationException(); }
        public Set<Long> hiddenProblemIds(Collection<Long> ids) { return Set.of(); }
        public Set<Long> solvedProblemIds(Long user,Collection<Long> ids) { return Set.of(); }
        public com.example.pojo.submission.LeaderboardEvents.Progress progress(com.example.pojo.submission.LeaderboardEvents.Query query) {
            long pending=available && !judged?1:0;
            return new com.example.pojo.submission.LeaderboardEvents.Progress(1,query.contestId(),null,0,pending,pending,Instant.now(),true);
        }
        public com.example.pojo.submission.LeaderboardEvents.Page replay(com.example.pojo.submission.LeaderboardEvents.Replay query) { throw new UnsupportedOperationException(); }
        public List<com.example.pojo.submission.SubmissionFacts.WrongSample> wrongSamples(Long problem,int limit) { return List.of(); }
        public com.example.pojo.submission.SubmissionFacts.Summaries summaries(Collection<Long> ids) { throw new UnsupportedOperationException(); }
        public com.example.pojo.submission.SubmissionFacts.ContestSnapshot contestSnapshot(Long id,java.time.LocalDateTime start,java.time.LocalDateTime end) {
            return new com.example.pojo.submission.SubmissionFacts.ContestSnapshot("fixture",Instant.now(),available && !judged ? 1 : 0,List.of());
        }
        public List<Long> protectingContestIds(Long id) { return List.of(3L); }
        public List<Long> affectedContestIds(Long id) { requireAvailable(); return scopeIds; }
        public ContestScoringContextVO scoringContext(Long id,Long problemId) {
            requireAvailable(); return new ContestScoringContextVO(id,problemId,com.example.pojo.enums.ContestScoringMode.ICPC,100);
        }
        public void enqueue(Long id,String version,List<Long> contests) { requireAvailable(); }
        public com.example.pojo.submission.EvaluationChangeReceipt prepare(com.example.pojo.submission.EvaluationChangeCommand command) {
            requireAvailable(); return new com.example.pojo.submission.EvaluationChangeReceipt(command.requestId(),"PREPARED",1,0,0,1);
        }
        public com.example.pojo.submission.EvaluationChangeReceipt commit(com.example.pojo.submission.EvaluationChangeCommand command) {
            requireAvailable(); return new com.example.pojo.submission.EvaluationChangeReceipt(command.requestId(),"COMMITTED",1,0,0,1);
        }
        public com.example.pojo.submission.EvaluationChangeReceipt status(com.example.pojo.submission.EvaluationChangeCommand command) {
            return commit(command);
        }
    }

    @Configuration(proxyBeanMethods=false)
    @org.springframework.boot.test.context.TestComponent
    @EnableAutoConfiguration
    @MapperScan({"com.example.contest.mapper","com.example.problem.mapper"})
    @ConfigurationPropertiesScan("com.example.common.properties")
    @ComponentScan("com.example.problem.domain.change")
    @Import({LocalProblemEvaluationDirectory.class,com.example.problem.domain.use.LocalProblemUseDirectory.class,
            com.example.problem.service.impl.ContestVisibilityServiceImpl.class,com.example.problem.service.impl.ProblemServiceImpl.class,
            com.example.problem.service.impl.TestCaseIndexAllocatorImpl.class,com.example.problem.service.impl.ProblemTestCaseServiceImpl.class,
            com.example.problem.service.impl.ProblemTestCaseMutationServiceImpl.class,com.example.problem.service.impl.ReferenceSolutionServiceImpl.class,
            com.example.problem.service.impl.ProblemSolutionServiceImpl.class,com.example.problem.controller.ProblemSolutionController.class,
            com.example.problem.config.SolutionVerificationExecutor.class,
            com.example.problem.service.impl.AiTestGenerationServiceImpl.class,com.example.problem.controller.AiTestGenerationController.class,
            com.example.problem.controller.ProblemAdminController.class,com.example.problem.service.ProblemAdminCommands.class,com.example.problem.service.impl.ProblemQueryServiceImpl.class,
            com.example.problem.service.impl.ProblemMetadataServiceImpl.class,com.example.problem.service.impl.ProblemTagCatalogServiceImpl.class,
            com.example.problem.service.impl.ProblemPersonalStateServiceImpl.class,
            com.example.contest.service.impl.LeaderboardServiceImpl.class,com.example.contest.coordination.ContestRejudgeBridge.class,
            com.example.contest.leaderboard.LeaderboardProjectionReader.class,com.example.contest.leaderboard.LeaderboardProjectionStore.class,
            LocalProblemCatalogDirectory.class,
            com.example.problem.ai.AiTestCaseAgentClient.class,com.example.problem.service.impl.DiscriminationScoringServiceImpl.class,
            com.example.problem.ai.task.AiTaskStore.class,com.example.problem.ai.task.AiTaskProperties.class,
            com.example.problem.controller.ProblemTestCaseAdminController.class,com.example.clients.judge.SandboxSlots.class,
            com.example.common.properties.JudgeProperties.class,com.example.common.properties.AiGenerationProperties.class,
            com.example.problem.controller.ProblemEvaluationChangeController.class,com.example.common.web.auth.CurrentUserAccess.class})
    static class Application {
        @Bean @org.springframework.context.annotation.Primary Participants participants() { return new Participants(); }
        @Bean com.example.common.user.UserProfileDirectory userProfiles() {
            return ids -> new com.example.pojo.vo.UserProfileBatchVO(List.of(),ids.stream().toList());
        }
        @Bean Clock clock() { return Clock.fixed(Instant.parse("2026-10-26T04:00:00Z"),ZoneId.of("Asia/Shanghai")); }
        @Bean SandboxExecutionService sandbox() {
            return new SandboxExecutionService() {
                public void requireReady() { }
                public Compilation compile(String owner,Language language,String source) {
                    return new Compilation(true,new CompiledProgram(language,new byte[]{1},null),"","");
                }
                public RunResult run(String owner,CompiledProgram program,String input,long time,long memory) {
                    long sum=java.util.Arrays.stream(input.trim().split("\\s+")).mapToLong(Long::parseLong).sum();
                    return new RunResult(false,false,false,0,0,1,1024,Long.toString(sum),"",true);
                }
            };
        }
    }
}
