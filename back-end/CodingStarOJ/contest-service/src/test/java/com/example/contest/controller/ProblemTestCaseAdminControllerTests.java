package com.example.contest.controller;

import com.example.problem.controller.ProblemTestCaseAdminController;

import com.example.common.result.Result;
import com.example.pojo.dto.SaveProblemTestCaseDTO;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ProblemTestCaseAdminVO;
import com.example.common.web.auth.RequireRole;
import com.example.problem.service.ProblemTestCaseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProblemTestCaseAdminControllerTests {
    private ProblemTestCaseService service;
    private ProblemTestCaseAdminController controller;

    @BeforeEach
    void setUp() {
        service = mock(ProblemTestCaseService.class);
        controller = new ProblemTestCaseAdminController(service);
    }

    @Test
    void controllerRequiresTeacherRole() {
        RequireRole requirement = ProblemTestCaseAdminController.class.getAnnotation(RequireRole.class);

        assertThat(requirement).isNotNull();
        assertThat(requirement.value()).containsExactly(UserRole.TEACHER);
    }

    @Test
    void createReturnsCreatedAndUsesServerAssignedCase() {
        SaveProblemTestCaseDTO request = request("4 5\n");
        ProblemTestCaseAdminVO created = view(8, false);
        when(service.create("a-plus-b", request)).thenReturn(created);

        ResponseEntity<Result<ProblemTestCaseAdminVO>> response = controller.create("a-plus-b", request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody().getCode()).isEqualTo(200);
        assertThat(response.getBody().getData().getCaseIndex()).isEqualTo(8);
        assertThat(response.getBody().getData().getExpectedOutput()).isEqualTo("generated\n");
    }

    @Test
    void listAndUpdateUseTheProblemAndStableIndex() {
        SaveProblemTestCaseDTO request = request("7 8\n");
        when(service.list("a-plus-b")).thenReturn(List.of(view(1, true)));
        when(service.update(eq("a-plus-b"), eq(4), eq(request))).thenReturn(view(4, false));

        assertThat(controller.list("a-plus-b").getData()).hasSize(1);
        assertThat(controller.update("a-plus-b", 4, request).getBody().getData().getCaseIndex()).isEqualTo(4);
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

    private SaveProblemTestCaseDTO request(String input) {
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
