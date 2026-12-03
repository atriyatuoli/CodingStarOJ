package com.example.contest.controller;

import com.example.problem.controller.ProblemTestCaseAdminController;

import com.example.common.properties.JudgeProperties;
import com.example.common.auth.SessionIdentity;
import com.example.common.web.auth.AuthContextFilter;
import com.example.common.web.auth.AuthInterceptor;
import com.example.common.web.auth.CurrentUser;
import com.example.problem.config.SolutionVerificationExecutor;
import com.example.pojo.dto.SaveProblemTestCaseDTO;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ProblemTestCaseAdminVO;
import com.example.common.web.auth.RequireRole;
import com.example.problem.service.ProblemTestCaseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProblemTestCaseAdminControllerTests {
    private ProblemTestCaseService service;
    private ProblemTestCaseAdminController controller;
    private SolutionVerificationExecutor executor;
    private MockMvc client;

    @BeforeEach
    void setUp() {
        service = mock(ProblemTestCaseService.class);
        executor = new SolutionVerificationExecutor(new JudgeProperties());
        controller = new ProblemTestCaseAdminController(service, executor);
        var session = new MockHttpSession();
        SessionIdentity.write(session, 10);
        var identities = new AuthContextFilter(id -> new CurrentUser(id, "teacher", "Teacher", UserRole.TEACHER));
        client = MockMvcBuilders.standaloneSetup(controller)
                .defaultRequest(get("/").session(session))
                .addFilters(identities)
                .addInterceptors(new AuthInterceptor())
                .build();
    }

    @AfterEach
    void closeExecutor() {
        executor.close();
    }

    @Test
    void controllerRequiresTeacherRole() {
        RequireRole requirement = ProblemTestCaseAdminController.class.getAnnotation(RequireRole.class);

        assertThat(requirement).isNotNull();
        assertThat(requirement.value()).containsExactly(UserRole.TEACHER);
    }

    @Test
    void createReturnsCreatedAndUsesServerAssignedCase() throws Exception {
        SaveProblemTestCaseDTO request = caseRequest("4 5\n");
        ProblemTestCaseAdminVO created = view(8, false);
        when(service.create("a-plus-b", request)).thenReturn(created);

        var pending = client.perform(post("/api/admin/problems/a-plus-b/test-cases")
                .contentType("application/json").content("{\"inputData\":\"4 5\\n\"}"))
                .andExpect(request().asyncStarted()).andReturn();
        pending.getAsyncResult(5000);
        client.perform(asyncDispatch(pending)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.caseIndex").value(8))
                .andExpect(jsonPath("$.data.expectedOutput").value("generated\n"));
    }

    @Test
    void listAndUpdateUseTheProblemAndStableIndex() throws Exception {
        SaveProblemTestCaseDTO request = caseRequest("7 8\n");
        when(service.list("a-plus-b")).thenReturn(List.of(view(1, true)));
        when(service.update(eq("a-plus-b"), eq(4), eq(request))).thenReturn(view(4, false));

        assertThat(controller.list("a-plus-b").getData()).hasSize(1);
        var pending = client.perform(put("/api/admin/problems/a-plus-b/test-cases/4")
                .contentType("application/json").content("{\"inputData\":\"7 8\\n\"}"))
                .andExpect(request().asyncStarted()).andReturn();
        pending.getAsyncResult(5000);
        client.perform(asyncDispatch(pending)).andExpect(status().isOk()).andExpect(jsonPath("$.data.caseIndex").value(4));
        verify(service).update("a-plus-b", 4, request);
    }

    @Test
    void deleteReturnsTheAcceptedOperation() {
        var operation=new com.example.pojo.vo.ProblemEvaluationChangeVO("00000000-0000-0000-0000-000000000017",1,
                "DELETE_CASE","RESOLVING",false,false,false,0,0,0,0,null,null,null);
        when(service.delete("a-plus-b",4,null)).thenReturn(operation);
        var response = controller.delete("a-plus-b", 4, null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody().getCode()).isEqualTo(200);
        assertThat(response.getBody().getData()).isEqualTo(operation);
        verify(service).delete("a-plus-b", 4, null);
    }

    private SaveProblemTestCaseDTO caseRequest(String input) {
        SaveProblemTestCaseDTO request = new SaveProblemTestCaseDTO();
        request.setInputData(input);
        return request;
    }

    private ProblemTestCaseAdminVO view(int index, boolean sample) {
        ProblemTestCaseAdminVO view = new ProblemTestCaseAdminVO();
        view.setCaseIndex(index);
        view.setExpectedOutput("generated\n");
        view.setSample(sample);
        return view;
    }
}
