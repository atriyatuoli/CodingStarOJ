package com.example.contest.controller;

import com.example.problem.controller.ProblemController;

import com.example.common.web.auth.CurrentUserAccess;

import com.example.common.exception.BusinessException;
import com.example.pojo.enums.ProblemPublicationStatus;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.common.web.auth.CurrentUser;
import com.example.problem.service.ProblemService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProblemControllerTests {
    private static final CurrentUser STUDENT = new CurrentUser(10L, "student", "Student", UserRole.STUDENT);
    private static final CurrentUser TEACHER = new CurrentUser(20L, "teacher", "Teacher", UserRole.TEACHER);

    private ProblemService problemService;
    private CurrentUserAccess userService;
    private ProblemController controller;

    @BeforeEach
    void setUp() {
        problemService = mock(ProblemService.class);
        userService = mock(CurrentUserAccess.class);
        controller = new ProblemController(problemService, userService);
    }

    @Test
    void studentCannotOpenDraftProblemEvenWhenReferenceSolutionIsActive() {
        when(problemService.getProblemDetail("draft-problem"))
                .thenReturn(problem(ProblemPublicationStatus.DRAFT, true, false));
        when(userService.requireCurrentUser()).thenReturn(STUDENT);

        assertThatThrownBy(() -> controller.getProblem("draft-problem"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
    }

    @Test
    void studentCannotOpenPublishedProblemWithoutActiveReferenceSolution() {
        when(problemService.getProblemDetail("unverified-problem"))
                .thenReturn(problem(ProblemPublicationStatus.PUBLISHED, false, false));
        when(userService.requireCurrentUser()).thenReturn(STUDENT);

        assertThatThrownBy(() -> controller.getProblem("unverified-problem"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
    }

    @Test
    void studentCanOpenPublishedProblemWithActiveReferenceSolution() {
        when(problemService.getProblemDetail("published-problem"))
                .thenReturn(problem(ProblemPublicationStatus.PUBLISHED, true, false));
        when(userService.requireCurrentUser()).thenReturn(STUDENT);

        ProblemDetailVO result = controller.getProblem("published-problem").getData();

        assertThat(result.getPublicationStatus()).isEqualTo(ProblemPublicationStatus.PUBLISHED.name());
        assertThat(result.getReferenceReady()).isTrue();
        assertThat(result.getArchived()).isFalse();
    }

    @Test
    void studentCannotOpenArchivedPublishedProblemEvenWhenReferenceSolutionRemainsActive() {
        when(problemService.getProblemDetail("archived-problem"))
                .thenReturn(problem(ProblemPublicationStatus.PUBLISHED, true, true));
        when(userService.requireCurrentUser()).thenReturn(STUDENT);

        assertThatThrownBy(() -> controller.getProblem("archived-problem"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
    }

    @Test
    void teacherCanOpenDraftProblemForReview() {
        when(problemService.getProblemDetail("draft-problem"))
                .thenReturn(problem(ProblemPublicationStatus.DRAFT, true, false));
        when(userService.requireCurrentUser()).thenReturn(TEACHER);

        ProblemDetailVO result = controller.getProblem("draft-problem").getData();

        assertThat(result.getPublicationStatus()).isEqualTo(ProblemPublicationStatus.DRAFT.name());
        assertThat(result.getReferenceReady()).isTrue();
        assertThat(result.getArchived()).isFalse();
    }

    private ProblemDetailVO problem(
            ProblemPublicationStatus publicationStatus,
            boolean referenceReady,
            boolean archived
    ) {
        ProblemDetailVO problem = new ProblemDetailVO();
        problem.setPublicationStatus(publicationStatus.name());
        problem.setReferenceReady(referenceReady);
        problem.setArchived(archived);
        return problem;
    }
}
