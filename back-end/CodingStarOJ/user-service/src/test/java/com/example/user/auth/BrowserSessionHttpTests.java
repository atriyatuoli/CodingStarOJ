package com.example.user.auth;

import com.example.common.web.auth.IdentityStoreFailureFilter;

import com.example.common.web.auth.AuthContextFilter;

import com.example.common.web.auth.AuthInterceptor;

import com.example.common.web.auth.RequireRole;

import com.example.common.web.auth.CurrentUser;

import com.example.common.web.auth.AuthContext;

import com.example.common.auth.PasswordHasher;
import com.example.common.properties.AuthProperties;
import com.example.common.properties.JudgeProperties;
import com.example.pojo.entity.UserEntity;
import com.example.common.web.config.WebConfig;
import com.example.common.web.config.BrowserSecurityConfig;
import com.example.user.controller.AuthController;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.user.mapper.UserMapper;
import com.example.user.identity.LocalUserIdentityDirectory;
import com.example.user.auth.AuthServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.session.MapSessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import com.example.common.result.Result;
import com.example.pojo.enums.UserRole;
import tools.jackson.databind.ObjectMapper;

import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

/** Public browser protocol; only the database boundary is substituted. Real Redis is exercised by the live smoke. */
@SpringBootTest(classes = BrowserSessionHttpTests.Application.class,
        properties = {"spring.profiles.active=session-test", "spring.cloud.nacos.discovery.enabled=false",
                "auth.login-counter-store=memory", "management.endpoint.health.group.readiness.include=readinessState"})
@AutoConfigureMockMvc
class BrowserSessionHttpTests {
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private UserMapper users;

    @BeforeEach
    void accountFacts() {
        UserEntity user = new UserEntity();
        user.setId(1L);
        user.setUsername("student");
        user.setNickname("Student");
        user.setRole("STUDENT");
        user.setPasswordHash(PasswordHasher.hash("student123"));
        when(users.selectOne(any())).thenReturn(user);
        when(users.selectById(1L)).thenReturn(user);
    }

    @Test
    void loginRequiresACsrfTokenEvenBeforeAuthentication() throws Exception {
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"student\",\"password\":\"student123\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    void csrfEndpointProvidesATokenForBrowserWrites() throws Exception {
        var result = mvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.headerName").value("X-CSRF-TOKEN"))
                .andReturn();
        var body = mapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.at("/data/token").asText()).isNotBlank();
        assertThat(result.getRequest().getSession(false)).isNotNull();
    }

    @Test
    void loginAndLogoutRequireFreshTokensAfterTheirSessionRotation() throws Exception {
        Browser anonymous = token(null);
        var login = mvc.perform(post("/api/auth/login").session(anonymous.session())
                        .header("X-CSRF-TOKEN", anonymous.token()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"student\",\"password\":\"student123\"}"))
                .andExpect(status().isOk()).andReturn();
        var authenticated = (MockHttpSession) login.getRequest().getSession(false);
        assertThat(authenticated.getId()).isNotEqualTo(anonymous.session().getId());
        mvc.perform(get("/api/auth/me").session(authenticated))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.username").value("student"));
        mvc.perform(post("/api/auth/logout").session(authenticated).header("X-CSRF-TOKEN", anonymous.token()))
                .andExpect(status().isForbidden());
        Browser loggedIn = token(authenticated);
        mvc.perform(post("/api/auth/logout").session(authenticated).header("X-CSRF-TOKEN", loggedIn.token()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
        Browser loggedOut = token(null);
        mvc.perform(post("/api/auth/login").session(loggedOut.session())
                        .header("X-CSRF-TOKEN", loggedIn.token()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"student\",\"password\":\"student123\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void forgedIdentityAndServiceCredentialsNeverReplaceBrowserAuthenticationOrCsrf() throws Exception {
        Browser anonymous = token(null);
        mvc.perform(post("/api/session-probe/teacher").session(anonymous.session())
                        .header("X-User-Id", "1").header("X-User-Role", "TEACHER")
                        .header("X-Internal-Token", "forged"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/session-probe/teacher").session(anonymous.session())
                        .header("X-CSRF-TOKEN", anonymous.token()).header("X-User-Role", "TEACHER"))
                .andExpect(status().isUnauthorized());
        Browser loggedIn = login();
        mvc.perform(post("/api/session-probe/teacher").session(loggedIn.session())
                        .header("X-CSRF-TOKEN", loggedIn.token()).header("X-User-Role", "TEACHER"))
                .andExpect(status().isForbidden());
    }

    @Test
    void accountDeletionAndPermissionChangesTakeEffectForAnExistingSession() throws Exception {
        Browser browser = login();
        UserEntity user = new UserEntity();
        user.setId(1L);
        user.setUsername("student");
        user.setRole("TEACHER");
        when(users.selectById(1L)).thenReturn(user);
        mvc.perform(post("/api/session-probe/teacher").session(browser.session())
                        .header("X-CSRF-TOKEN", browser.token()))
                .andExpect(status().isOk());
        when(users.selectById(1L)).thenReturn(null);
        mvc.perform(get("/api/auth/me").session(browser.session())).andExpect(status().isUnauthorized());
    }

    @Test
    void anUnavailableIdentityStoreCannotAuthorizeAWritingRequest() throws Exception {
        Browser browser = login();
        when(users.selectById(1L)).thenThrow(new DataAccessResourceFailureException("private connection details"));
        mvc.perform(post("/api/session-probe/teacher").session(browser.session())
                        .header("X-CSRF-TOKEN", browser.token()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("Session or identity store unavailable"));
        assertThat(AuthContext.current()).isNull();
    }

    @Test
    void onlyExplicitOriginsCanSendCredentialedRequests() throws Exception {
        mvc.perform(options("/api/auth/login").header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "content-type,x-csrf-token"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));
        mvc.perform(get("/api/auth/csrf").header("Origin", "https://untrusted.example"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void unknownSessionVersionsAndLegacyObjectsDoNotAuthenticate() throws Exception {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("codingstar.auth.version", "2");
        session.setAttribute("codingstar.auth.userId", "1");
        session.setAttribute("CODINGSTAR_CURRENT_USER", new CurrentUser(1L, "teacher", "Teacher", UserRole.TEACHER));
        mvc.perform(get("/api/auth/me").session(session).header("X-User-Role", "TEACHER"))
                .andExpect(status().isUnauthorized());
    }

    private Browser token(MockHttpSession session) throws Exception {
        var request = get("/api/auth/csrf");
        if (session != null) request.session(session);
        var result = mvc.perform(request).andExpect(status().isOk()).andReturn();
        return new Browser((MockHttpSession) result.getRequest().getSession(false),
                mapper.readTree(result.getResponse().getContentAsByteArray()).at("/data/token").asText());
    }

    private Browser login() throws Exception {
        Browser anonymous = token(null);
        var result = mvc.perform(post("/api/auth/login").session(anonymous.session())
                        .header("X-CSRF-TOKEN", anonymous.token()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"student\",\"password\":\"student123\"}"))
                .andExpect(status().isOk()).andReturn();
        return token((MockHttpSession) result.getRequest().getSession(false));
    }

    private record Browser(MockHttpSession session, String token) {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @EnableConfigurationProperties({AuthProperties.class, JudgeProperties.class})
    @Import({AuthController.class, AuthServiceImpl.class, LoginRateLimiter.class,
            AuthContextFilter.class, LocalUserIdentityDirectory.class, AuthInterceptor.class, WebConfig.class, BrowserSecurityConfig.class,
            IdentityStoreFailureFilter.class, GlobalExceptionHandler.class, TeacherProbe.class})
    static class Application {
        @Bean
        MapSessionRepository sessionRepository() {
            return new MapSessionRepository(new ConcurrentHashMap<>());
        }

        @Bean
        UserMapper userMapper() {
            return mock(UserMapper.class);
        }
    }

    @RestController
    static class TeacherProbe {
        @PostMapping("/api/session-probe/teacher")
        @RequireRole(UserRole.TEACHER)
        Result<Void> write() {
            return Result.success();
        }
    }
}
