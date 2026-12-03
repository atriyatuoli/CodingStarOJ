package com.example.contest;

import com.example.common.properties.JudgeProperties;
import com.example.common.properties.JudgeServiceProperties;
import com.example.common.result.Result;
import com.example.pojo.dto.CreateSubmissionDTO;
import com.example.pojo.dto.PublishAiProblemGenerationDTO;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.pojo.vo.SubmissionVO;
import com.example.contest.config.OpenApiConfig;
import com.example.common.web.config.BrowserSecurityConfig;
import com.example.contest.controller.HealthController;
import com.example.common.web.exception.GlobalExceptionHandler;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Exercises Boot's actual MVC, Jackson and springdoc configuration without a business database. */
@SpringBootTest(classes = FrameworkCompatibilityTests.ApiApplication.class,
        properties = "spring.profiles.active=compatibility-test")
@AutoConfigureMockMvc
class FrameworkCompatibilityTests {
    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void anonymousHealthKeepsThePublicResultEnvelope() throws Exception {
        mvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.status").value("UP"))
                .andExpect(jsonPath("$.data.remoteHost").isEmpty());
    }

    @Test
    void openApiCanDescribeControllersWithTheGlobalExceptionHandlerPresent() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi").value("3.0.1"))
                .andExpect(jsonPath("$.info.version").value("1.0.0"))
                .andExpect(jsonPath("$.paths['/api/health'].get.responses['200']").exists());
    }

    @Test
    void unsupportedMethodsKeepTheExistingErrorEnvelope() throws Exception {
        mvc.perform(post("/api/health").with(csrf()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value(405))
                .andExpect(jsonPath("$.message").value("Method Not Allowed"))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void submissionResponsesKeepNumericIdsIsoDatesAndEnumNames() throws Exception {
        SubmissionVO submission = new SubmissionVO();
        submission.setSubmissionId(9_007_199_254_740_993L);
        submission.setUserId(42L);
        submission.setProblemId("a-plus-b");
        submission.setLanguage(Language.CPP17);
        submission.setStatus(SubmissionStatus.FINISHED);
        submission.setVerdict(Verdict.ACCEPTED);
        submission.setCreatedAt(LocalDateTime.of(2026, 10, 20, 12, 34, 56));

        var json = objectMapper.readTree(objectMapper.writeValueAsBytes(Result.success(submission)));

        assertThat(json.at("/data/submissionId").isIntegralNumber()).isTrue();
        assertThat(json.at("/data/submissionId").longValue()).isEqualTo(9_007_199_254_740_993L);
        assertThat(json.at("/data/userId").longValue()).isEqualTo(42L);
        assertThat(json.at("/data/problemId").textValue()).isEqualTo("a-plus-b");
        assertThat(json.at("/data/language").textValue()).isEqualTo("CPP17");
        assertThat(json.at("/data/status").textValue()).isEqualTo("FINISHED");
        assertThat(json.at("/data/verdict").textValue()).isEqualTo("ACCEPTED");
        assertThat(json.at("/data/createdAt").textValue()).isEqualTo("2026-10-20T12:34:56");
        assertThat(json.at("/data/finishedAt").isNull()).isTrue();
    }

    @Test
    void ordinaryAndContestRequestsKeepTheirExistingJsonShape() throws Exception {
        String ordinary = """
                {"problemId":"a-plus-b","language":"JAVA21","sourceCode":"class Main {}"}
                """;
        CreateSubmissionDTO ordinaryRequest = objectMapper.readValue(ordinary, CreateSubmissionDTO.class);
        assertThat(ordinaryRequest.getContestId()).isNull();
        assertThat(ordinaryRequest.getLanguage()).isEqualTo(Language.JAVA21);

        String contest = """
                {"problemId":"a-plus-b","language":"CPP17","sourceCode":"int main() {}","contestId":42}
                """;
        CreateSubmissionDTO contestRequest = objectMapper.readValue(contest, CreateSubmissionDTO.class);
        assertThat(contestRequest.getContestId()).isEqualTo(42L);
        assertThat(contestRequest.getProblemId()).isEqualTo("a-plus-b");
        assertThat(contestRequest.getSourceCode()).isEqualTo("int main() {}");
    }

    @Test
    void requestsKeepIgnoringAdditionalClientFields() throws Exception {
        CreateSubmissionDTO request = objectMapper.readValue("""
                {"problemId":"a-plus-b","language":"CPP17","sourceCode":"int main() {}",
                 "clientOnlyField":true}
                """, CreateSubmissionDTO.class);

        assertThat(request.getProblemId()).isEqualTo("a-plus-b");
        assertThat(request.getLanguage()).isEqualTo(Language.CPP17);
        assertThat(request.getSourceCode()).isEqualTo("int main() {}");
    }

    @Test
    void existingNumericEnumRequestsKeepTheirLanguageAndContestId() throws Exception {
        CreateSubmissionDTO request = objectMapper.readValue("""
                {"problemId":"a-plus-b","language":1,"sourceCode":"int main() {}","contestId":"42"}
                """, CreateSubmissionDTO.class);

        assertThat(request.getLanguage()).isEqualTo(Language.CPP17);
        assertThat(request.getContestId()).isEqualTo(42L);
    }

    @Test
    void nullPublishConfirmationKeepsItsExistingFalseValue() throws Exception {
        PublishAiProblemGenerationDTO request = objectMapper.readValue(
                "{\"confirm\":null}", PublishAiProblemGenerationDTO.class);

        assertThat(request.isConfirm()).isFalse();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @EnableConfigurationProperties({JudgeProperties.class, JudgeServiceProperties.class})
    @Import({HealthController.class, GlobalExceptionHandler.class, OpenApiConfig.class, BrowserSecurityConfig.class})
    static class ApiApplication {
    }
}
