package com.example.user.profile;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.properties.JudgeProperties;
import com.example.pojo.entity.UserEntity;
import com.example.common.web.config.BrowserSecurityConfig;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.user.controller.CoachStudentDirectoryController;
import com.example.user.mapper.UserMapper;
import com.example.user.service.impl.CoachStudentDirectoryServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = UserProfileHttpTests.Application.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "management.endpoint.health.group.readiness.include=readinessState",
        "service.internal.caller-tokens.oj-core=fixture-core-token",
        "service.internal.coach-token=fixture-oj-coach",
        "service.internal.assignment-token=fixture-oj-assignment"})
@AutoConfigureMockMvc
class UserProfileHttpTests {
    @Autowired
    private MockMvc client;
    @Autowired
    private UserMapper users;

    @BeforeEach
    void setUp() {
        reset(users);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), UserEntity.class);
    }

    @Test
    void identityRequiresServiceCredentialsAndReturnsCurrentRoleWithoutPassword() throws Exception {
        client.perform(get("/internal/v1/users/7/identity").header("X-User-Role", "TEACHER"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(users);
        UserEntity user = new UserEntity();
        user.setId(7L);
        user.setUsername("account");
        user.setRole("STUDENT");
        user.setPasswordHash("private-password-hash");
        when(users.selectById(7L)).thenReturn(user);
        String response = client.perform(get("/internal/v1/users/7/identity")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.userId").value(7))
                .andExpect(jsonPath("$.data.role").value("STUDENT"))
                .andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain("password", "private-password-hash");
    }

    @Test
    void missingIdentityIsAnExplicitDomain404() throws Exception {
        client.perform(get("/internal/v1/users/7/identity")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("USER_NOT_FOUND"));
    }

    private MockHttpServletRequestBuilder studentLookup(String caller, String token, String body) {
        return post("/internal/coach/users/students")
                .header("X-Internal-Caller", caller).header("X-Internal-Token", token)
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @ParameterizedTest
    @ValueSource(strings = {"oj-coach", "oj-assignment"})
    void studentDirectoryReturnsOnlyStudentIdsAndNames(String caller) throws Exception {
        UserEntity student = new UserEntity();
        student.setId(11L);
        student.setUsername("alice");
        student.setRole("STUDENT");
        student.setPasswordHash("private-password-hash");
        when(users.selectStudentsByUsername(any())).thenCallRealMethod();
        when(users.selectList(any())).thenReturn(List.of(student));

        client.perform(studentLookup(caller, "fixture-" + caller, "{\"usernames\":[\"alice\",\"absent\",\"alice\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.students.length()").value(1))
                .andExpect(jsonPath("$.data.students[0].length()").value(2))
                .andExpect(jsonPath("$.data.students[0].id").value(11))
                .andExpect(jsonPath("$.data.students[0].username").value("alice"));
        verify(users).selectStudentsByUsername(List.of("alice", "absent"));
    }

    @Test
    void studentDirectoryRejectsOtherCallersAndInvalidRequestsBeforeAccessingTheDatabase() throws Exception {
        String body = "{\"usernames\":[\"alice\"]}";
        client.perform(studentLookup("oj-core", "fixture-core-token", body))
                .andExpect(status().isForbidden());
        client.perform(studentLookup("oj-assignment", "fixture-oj-coach", body))
                .andExpect(status().isUnauthorized());
        client.perform(studentLookup("oj-assignment", "fixture-oj-assignment", "{\"usernames\":[]}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(users);
    }

    @Test
    void browserIdentityAndForgedRoleHeadersCannotAuthenticateAProfileLookup() throws Exception {
        client.perform(post("/internal/v1/users/profiles/batch")
                        .cookie(new jakarta.servlet.http.Cookie("JSESSIONID", "browser-session"))
                        .header("X-User-Id", "1").header("X-User-Role", "TEACHER")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userIds\":[7]}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(401));
        verifyNoInteractions(users);
    }

    @Test
    void invalidServiceCredentialsCannotQueryProfiles() throws Exception {
        client.perform(batch("{\"userIds\":[7]}").header("X-Internal-Token", "wrong-token"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(users);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"userIds\":null}", "{\"userIds\":[null]}",
            "{\"userIds\":[0]}", "{\"userIds\":[-1]}", "{\"userIds\":[9223372036854775808]}"})
    void invalidBatchesAreRejectedBeforeTheDatabase(String body) throws Exception {
        client.perform(batch(body)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(users);
    }

    @Test
    void oversizedBatchIsRejectedInsteadOfTruncated() throws Exception {
        client.perform(batch("{\"userIds\":" + LongStream.rangeClosed(1, 201).boxed().toList() + "}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(users);
    }

    @Test
    void emptyBatchDoesNotReadTheDatabase() throws Exception {
        client.perform(batch("{\"userIds\":[]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.profiles").isEmpty())
                .andExpect(jsonPath("$.data.missingUserIds").isEmpty());
        verifyNoInteractions(users);
    }

    @Test
    void aFullBatchReturnsEveryFoundUserWithoutSensitiveFields() throws Exception {
        List<UserEntity> found = LongStream.rangeClosed(1, 200).mapToObj(id -> {
            UserEntity user = new UserEntity();
            user.setId(id);
            user.setNickname("选手" + id);
            user.setUsername("private-account");
            user.setPasswordHash("private-password-hash");
            user.setRole("TEACHER");
            return user;
        }).toList();
        when(users.selectList(any())).thenReturn(found);

        String body = client.perform(batch("{\"userIds\":" + LongStream.rangeClosed(1, 200).boxed().toList() + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.profiles.length()").value(200))
                .andExpect(jsonPath("$.data.profiles[199].userId").value(200))
                .andExpect(jsonPath("$.data.missingUserIds").isEmpty())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("username", "password", "role", "createdAt", "updatedAt",
                "private-account", "private-password-hash", "TEACHER");
    }

    @Test
    void anExistingUserWithoutANicknameIsNotReportedAsMissing() throws Exception {
        UserEntity user = new UserEntity();
        user.setId(7L);
        when(users.selectList(any())).thenReturn(List.of(user));

        client.perform(batch("{\"userIds\":[7,99]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.profiles[0].userId").value(7))
                .andExpect(jsonPath("$.data.profiles[0].nickname").isEmpty())
                .andExpect(jsonPath("$.data.missingUserIds.length()").value(1))
                .andExpect(jsonPath("$.data.missingUserIds[0]").value(99));
    }

    @Test
    void dependencyFailureReturns503WithoutMissingUsersOrDatabaseDetails() throws Exception {
        when(users.selectList(any())).thenThrow(new DataAccessResourceFailureException("private-jdbc-diagnostic"));

        String body = client.perform(batch("{\"userIds\":[7,99]}"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value(503))
                .andExpect(jsonPath("$.message").value("User profiles unavailable"))
                .andExpect(jsonPath("$.data").isEmpty()).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("missingUserIds", "private-jdbc-diagnostic");
    }

    private MockHttpServletRequestBuilder batch(String body) {
        return post("/internal/v1/users/profiles/batch")
                .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void authenticatedBatchReturnsOnlyPublicProfilesAndExplicitlyMissingIds() throws Exception {
        UserEntity user = new UserEntity();
        user.setId(7L);
        user.setNickname("公开昵称");
        user.setUsername("private-account");
        user.setPasswordHash("private-password-hash");
        user.setRole("TEACHER");
        when(users.selectList(any())).thenReturn(List.of(user));

        client.perform(post("/internal/v1/users/profiles/batch")
                        .header("X-Internal-Caller", "oj-core")
                        .header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userIds\":[7,99,7]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.profiles.length()").value(1))
                .andExpect(jsonPath("$.data.profiles[0].userId").value(7))
                .andExpect(jsonPath("$.data.profiles[0].nickname").value("公开昵称"))
                .andExpect(jsonPath("$.data.profiles[0].length()").value(2))
                .andExpect(jsonPath("$.data.missingUserIds[0]").value(99));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @ConfigurationPropertiesScan("com.example.common.properties")
    @ComponentScan({"com.example.common.web.internal", "com.example.user.profile", "com.example.user.identity"})
    @Import({JudgeProperties.class, BrowserSecurityConfig.class, GlobalExceptionHandler.class,
            CoachStudentDirectoryController.class, CoachStudentDirectoryServiceImpl.class})
    static class Application {
        @Bean
        UserMapper userMapper() {
            return mock(UserMapper.class);
        }
    }
}
