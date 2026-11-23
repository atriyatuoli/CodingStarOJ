package com.example.coach;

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
        "spring.cloud.nacos.discovery.enabled=false", "spring.cloud.discovery.enabled=false"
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
    @Autowired MockMvc http;

    @Test
    void anonymousCoachRoutesRequireLoginAndWritesRequireCsrf() throws Exception {
        http.perform(get("/api/coach/submissions/9/eligibility")).andExpect(status().isUnauthorized());
        http.perform(get("/api/admin/coach/assignments")).andExpect(status().isUnauthorized());
        http.perform(post("/api/coach/submissions/9/sessions").contentType("application/json")
                .content("{\"consent\":true,\"requestId\":\"one\"}")).andExpect(status().isForbidden());
    }
}
