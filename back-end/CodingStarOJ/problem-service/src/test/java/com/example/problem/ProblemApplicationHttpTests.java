package com.example.problem;

import com.example.common.auth.SessionIdentity;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.pojo.enums.UserRole;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.session.MapSessionRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.contains;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
@Import(ProblemApplicationHttpTests.TestSessions.class)
class ProblemApplicationHttpTests {
    @TestConfiguration(proxyBeanMethods = false)
    static class TestSessions {
        @Bean
        MapSessionRepository sessionRepository() {
            return new MapSessionRepository(new ConcurrentHashMap<>());
        }
    }
    @Autowired private MockMvc client;
    @Autowired private JdbcTemplate db;
    @MockitoBean private UserIdentityDirectory identities;

    @Test
    @Transactional
    void onlyNewTagsMayOmitTheirCode() throws Exception {
        var session = new MockHttpSession();
        SessionIdentity.write(session, 7L);
        when(identities.findIdentity(7L)).thenReturn(new CurrentUser(7L, "t", "T", UserRole.TEACHER));
        String path = "/api/problem-tags/manage";
        String body = """
                {"displayName":"自动编号","category":"ALGORITHM"%s}
                """;
        for (String field : new String[]{"", ",\"code\":null", ",\"code\":\"\"", ",\"code\":\"   \""}) {
            client.perform(post(path).session(session).with(csrf()).contentType("application/json")
                            .content(body.formatted(field)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.matchesPattern("TAG_[0-9A-F]{10}")));
        }
        client.perform(get(path).session(session).param("keyword", "TAG_"))
                .andExpect(jsonPath("$.data.total").value(4));
        client.perform(post(path).session(session).with(csrf()).contentType("application/json")
                        .content(body.formatted(",\"code\":\" manual \"")))
                .andExpect(jsonPath("$.data").value("MANUAL"));
        client.perform(put(path + "/MANUAL").session(session).with(csrf()).contentType("application/json")
                        .content(body.formatted("")))
                .andExpect(status().isBadRequest());
        client.perform(post(path).session(session).with(csrf()).contentType("application/json")
                        .content(body.formatted(",\"code\":\"!\"")))
                .andExpect(status().isBadRequest());
    }

    @Test
    @Transactional
    void tagPagesFilterBeforePagingAndCountOnlyMatchingTags() throws Exception {
        var session = new MockHttpSession();
        SessionIdentity.write(session, 7L);
        when(identities.findIdentity(7L)).thenReturn(new CurrentUser(7L, "t", "T", UserRole.TEACHER));
        String path = "/api/problem-tags/manage";
        for (int index = 0; index < 25; index++) {
            db.update("""
                    INSERT INTO oj_knowledge_tag(code,category,display_name,active,created_at,updated_at)
                    VALUES (?, ?, '同名测试', ?, NOW(), NOW())
                    """, "UNIT_" + (100 + index), index == 24 ? "SYNTAX" : "ALGORITHM", index != 23);
        }
        client.perform(get(path).session(session).param("page","2").param("pageSize","10")
                        .param("keyword","unit_").param("active","true").param("category","ALGORITHM"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(23))
                .andExpect(jsonPath("$.data.categoryCounts.SYNTAX").value(1))
                .andExpect(jsonPath("$.data.items.length()").value(10))
                .andExpect(jsonPath("$.data.items[0].code").value("UNIT_110"));
        client.perform(get(path).session(session).param("page","99").param("keyword","同名"))
                .andExpect(jsonPath("$.data.page").value(2)).andExpect(jsonPath("$.data.items.length()").value(5));
        client.perform(get(path).session(session).param("active","false"))
                .andExpect(jsonPath("$.data.items[*].code").value(contains("UNIT_123")));
        client.perform(get(path).session(session).param("keyword","%"))
                .andExpect(jsonPath("$.data.total").value(0)).andExpect(jsonPath("$.data.items").isEmpty());
        client.perform(get(path).session(session).param("pageSize","101")).andExpect(status().isBadRequest());
    }

    @Test
    @Transactional
    void customCategoriesPersistWithoutAppearingAsTags() throws Exception {
        String path = "/api/problem-tags/manage";
        String categories = path + "/categories";
        String body = """
                {"displayName":" 数学 "}
                """;
        String tag = """
                {"code":"MATH_COUNT","displayName":"计数","category":"数学"}
                """;
        var session = new MockHttpSession();
        SessionIdentity.write(session, 7L);
        client.perform(get(categories)).andExpect(status().isUnauthorized());
        when(identities.findIdentity(7L)).thenReturn(new CurrentUser(7L, "s", "S", UserRole.STUDENT));
        client.perform(post(categories).session(session).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        when(identities.findIdentity(7L)).thenReturn(new CurrentUser(7L, "t", "T", UserRole.TEACHER));
        client.perform(post(categories).session(session).contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        client.perform(post(path).session(session).with(csrf()).contentType("application/json").content(tag))
                .andExpect(status().isBadRequest());
        client.perform(post(categories).session(session).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isOk());
        client.perform(get(categories).session(session)).andExpect(jsonPath("$.data").value(contains("数学")));
        for (String duplicate : new String[]{"数学", "算法", "algorithm"}) {
            client.perform(post(categories).session(session).with(csrf()).contentType("application/json")
                    .content(body.replace("数学", duplicate))).andExpect(status().isConflict());
        }
        client.perform(put(path + "/@CATEGORY:数学/active?active=true").session(session).with(csrf()))
                .andExpect(status().isNotFound());
        client.perform(get(path).session(session)).andExpect(jsonPath("$.data.items[?(@.category == '@ROOT')]").isEmpty())
                .andExpect(jsonPath("$.data.categoryCounts['数学']").value(0));
        client.perform(post(path).session(session).with(csrf()).contentType("application/json").content(tag))
                .andExpect(status().isOk());
        client.perform(get("/api/problem-tags").param("category", "数学"))
                .andExpect(jsonPath("$.data[*].code").value(contains("MATH_COUNT")));
        client.perform(get("/api/problem-tags")).andExpect(jsonPath("$.data[?(@.category == '@ROOT')]").isEmpty());
    }

    @Test
    @Transactional
    void teachersManageStableTagCodesAndOnlyActiveTagsArePublic() throws Exception {
        String path = "/api/problem-tags/manage";
        String body = """
                {"code":"sort","category":"ALGORITHM","displayName":"排序"}
                """;
        var session = new MockHttpSession();
        SessionIdentity.write(session, 7L);
        client.perform(get(path)).andExpect(status().isUnauthorized());
        when(identities.findIdentity(7L)).thenReturn(new CurrentUser(7L, "s", "S", UserRole.STUDENT));
        client.perform(post(path).session(session).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        when(identities.findIdentity(7L)).thenReturn(new CurrentUser(7L, "t", "T", UserRole.TEACHER));
        client.perform(post(path).session(session).contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        client.perform(post(path).session(session).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isOk());
        client.perform(post(path).session(session).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isConflict());
        client.perform(put(path + "/SORT").session(session).with(csrf()).contentType("application/json")
                .content(body.replace("排序", "排序算法"))).andExpect(status().isOk());
        client.perform(put(path + "/SORT/active?active=false").session(session).with(csrf()))
                .andExpect(status().isOk());
        client.perform(get(path).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[?(@.code == 'SORT')].active").value(contains(false)));
        client.perform(get("/api/problem-tags?category=ALGORITHM"))
                .andExpect(jsonPath("$.data[?(@.code == 'SORT')]").isEmpty());
        client.perform(put(path + "/SORT/active?active=true").session(session).with(csrf()))
                .andExpect(status().isOk());
        client.perform(get("/api/problem-tags?category=ALGORITHM"))
                .andExpect(jsonPath("$.data[?(@.code == 'SORT')].displayName").value(contains("排序算法")));
        db.update("INSERT INTO oj_problem_tag(problem_id, tag_code, created_at) VALUES (42, 'SORT', NOW())");
        client.perform(get(path).session(session))
                .andExpect(jsonPath("$.data.items[?(@.code == 'SORT')].problemCount").value(contains(1)));
        client.perform(put(path + "/SORT/active?active=false").session(session).with(csrf()))
                .andExpect(status().isConflict());
        client.perform(post(path).session(session).with(csrf()).contentType("application/json")
                .content(body.replace("sort", "dp").replace("排序", "动态规划"))).andExpect(status().isOk());
        db.update("""
                INSERT INTO oj_ai_problem_generation(id, user_id, status, stage, topic_hint, difficulty,
                    target_languages, tag_codes, requested_test_count, request_hash, created_at)
                VALUES ('test-tag', 7, 'PENDING', 'INIT', 'test', 'EASY', 'CPP17', 'SORT,DP', 1, 'hash', NOW())
                """);
        client.perform(put(path + "/DP/active?active=false").session(session).with(csrf()))
                .andExpect(status().isConflict());
    }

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
