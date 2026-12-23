package com.example.coach;

import com.example.coach.config.CoachSettings;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:coachweb;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.sql.init.mode=always","spring.sql.init.data-locations=optional:classpath:empty-coach-data.sql","spring.sql.init.schema-locations=classpath:coach-schema.sql",
        "spring.cloud.nacos.discovery.enabled=false", "spring.cloud.discovery.enabled=false",
        "service.internal.caller-tokens.oj-problem=fixture-problem", "service.internal.coach-token=fixture-coach"
})
@org.springframework.context.annotation.Import(CoachApplicationTests.Sessions.class)
@AutoConfigureMockMvc
class CoachApplicationTests {
    @org.springframework.boot.test.context.TestConfiguration
    static class Sessions {
        @org.springframework.context.annotation.Bean
        org.springframework.session.MapSessionRepository sessionRepository() {
            return new org.springframework.session.MapSessionRepository(new java.util.concurrent.ConcurrentHashMap<>());
        }
    }
    private org.springframework.mock.web.MockHttpSession login(long id, com.example.pojo.enums.UserRole role) {
        var session = new org.springframework.mock.web.MockHttpSession();
        com.example.common.auth.SessionIdentity.write(session, id);
        org.mockito.Mockito.when(users.findIdentity(id)).thenReturn(
                new com.example.common.web.auth.CurrentUser(id, "fixture", "", role));
        return session;
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void retiredReviewRoutesCannotReadWriteOrExportEvenWithTeacherSession() throws Exception {
        var teacher = login(41, com.example.pojo.enums.UserRole.TEACHER);
        var student = login(43, com.example.pojo.enums.UserRole.STUDENT);
        database.update("""
                INSERT INTO oj_coach_review(teacher_id, sample_id, flipped, preference, correction)
                VALUES (41, 'v1/window-1', FALSE, 'TIE', 'previous review')
                """);
        String path = "/api/admin/coach/evaluations";
        for (var session : java.util.List.of(teacher, student)) {
            http.perform(get(path).session(session)).andExpect(status().isNotFound());
            http.perform(get(path + "/export").session(session)).andExpect(status().isNotFound());
            http.perform(post(path + "/window-2").session(session)
                    .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                    .contentType("application/json").content("{\"choice\":\"LEFT\"}"))
                    .andExpect(status().isNotFound());
        }
        org.assertj.core.api.Assertions.assertThat(database.queryForList(
                "SELECT correction FROM oj_coach_review WHERE teacher_id IN (41,43)", String.class))
                .containsExactly("previous review");
    }
    @Autowired MockMvc http;
    @Autowired org.springframework.jdbc.core.JdbcTemplate database;
    @Autowired CoachSettings settings;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.example.common.web.auth.UserIdentityDirectory users;

    @Test
    void onlyTheAuthenticatedProblemOwnerMayRequestALiveRunPermission() throws Exception {
        String path = "/internal/coach/runs/11111111-1111-4111-8111-111111111111/permission";
        http.perform(get(path)).andExpect(status().isUnauthorized());
        http.perform(get(path).header("X-Internal-Caller","oj-coach").header("X-Internal-Token","fixture-coach"))
                .andExpect(status().isForbidden());
        http.perform(get(path).header("X-Internal-Caller","oj-problem").header("X-Internal-Token","fixture-problem"))
                .andExpect(status().isForbidden());
    }

    @Test
    void problemCallerReceivesOnlyTheBindingOfTheCurrentRun() throws Exception {
        var session = java.util.UUID.randomUUID().toString();
        var task = java.util.UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        database.update("""
                INSERT INTO oj_coach_session(id,user_id,submission_id,problem_id,evaluation_version,consent_disclosure,
                  consent_at,expires_at,status,candidate_id,candidate_input) VALUES(?,11,21,7,NULL,'test',?,?,'RUNNING','c','2')
                """,session,now,now+60000);
        database.update("""
                INSERT INTO oj_coach_task(id,session_id,user_id,submission_id,request_id,action,candidate_id,status,created_at,deadline)
                VALUES(?,?,11,21,'test','RUN','c','RUNNING',?,?)
                """,task,session,now,now+60000);
        org.mockito.Mockito.when(users.findIdentity(11L)).thenReturn(new com.example.common.web.auth.CurrentUser(
                11L,"student","",com.example.pojo.enums.UserRole.STUDENT));
        settings.setProviderDisclosure("test");
        settings.setEnabled(true);
        try {
            var request = get("/internal/coach/runs/" + task + "/permission").header("X-Internal-Caller","oj-problem")
                    .header("X-Internal-Token","fixture-problem");
            http.perform(request).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                    .andExpect(jsonPath("$.data.taskId").value(task)).andExpect(jsonPath("$.data.userId").value(11))
                    .andExpect(jsonPath("$.data.submissionId").value(21)).andExpect(jsonPath("$.data.problemId").value(7))
                    .andExpect(jsonPath("$.data.inputDigest").value("d4735e3a265e16eee03f59718b9b5d03019c07d8b6c51f90da3a666eec13ab35"))
                    .andExpect(jsonPath("$.data.candidateInput").doesNotExist());
            database.update("UPDATE oj_coach_task SET status='DONE' WHERE id=?",task);
            http.perform(request).andExpect(status().isForbidden());
        } finally {
            settings.setEnabled(false);
            database.update("DELETE FROM oj_coach_task WHERE id=?",task);
            database.update("DELETE FROM oj_coach_session WHERE id=?",session);
        }
    }

    @Test
    void anonymousCoachRoutesRequireLoginAndWritesRequireCsrf() throws Exception {
        http.perform(post("/api/coach/sessions/other/prediction").contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        http.perform(get("/api/coach/chat")).andExpect(status().isUnauthorized());
        http.perform(get("/api/coach/chat/x/events")).andExpect(status().isUnauthorized());
        http.perform(post("/api/coach/chat").contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        http.perform(get("/api/coach/submissions/9/eligibility")).andExpect(status().isUnauthorized());
        http.perform(post("/api/coach/submissions/9/sessions").contentType("application/json")
                .content("{\"consent\":true,\"requestId\":\"one\"}")).andExpect(status().isForbidden());
    }

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.example.coach.client.CoachHttpClient remote;
}
