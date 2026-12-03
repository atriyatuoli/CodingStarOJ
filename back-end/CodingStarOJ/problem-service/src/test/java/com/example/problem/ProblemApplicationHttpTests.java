package com.example.problem;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Boots the deployable application without a core, user, contest or submission database. */
@SpringBootTest(classes = ProblemApplication.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:standalone-problem;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.sql.init.mode=always", "spring.sql.init.schema-locations=classpath:problem-test-schema.sql",
        "problem.evaluation-change.relay-enabled=false",
        "ai.dispatch.publisher-enabled=false", "ai.dispatch.consumer-enabled=false", "ai.dispatch.worker-enabled=false",
        "service.internal.caller-tokens.oj-core=fixture-core-token"})
@AutoConfigureMockMvc
class ProblemApplicationHttpTests {
    @Autowired private MockMvc client;

    @Test
    void independentApplicationServesTheOwnedCatalogWithoutTheCore() throws Exception {
        client.perform(get("/api/problem-tags"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].code").value("array"))
                .andExpect(jsonPath("$.data[0].displayName").value("Array"));
    }

    @Test
    void internalFactsRequireTheOwnerCredentialAndUseTheOwnedDatabase() throws Exception {
        client.perform(get("/internal/v1/problems/absent/facts"))
                .andExpect(status().isUnauthorized());
        client.perform(get("/internal/v1/problems/absent/facts")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(404));
    }

    @Test
    void serviceCredentialsCannotGrantBrowserTeacherAccessToCandidatePackages() throws Exception {
        client.perform(get("/api/admin/problem-generations/fixture")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(401));
    }
}
