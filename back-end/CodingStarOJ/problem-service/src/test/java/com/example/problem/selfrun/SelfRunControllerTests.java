package com.example.problem.selfrun;

import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.common.properties.JudgeServiceProperties;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.UserRole;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SelfRunControllerTests {
    final CurrentUserAccess users = mock(CurrentUserAccess.class);
    final ProblemService problems = mock(ProblemService.class);
    final ContestVisibilityService visibility = mock(ContestVisibilityService.class);
    final SelfRunStore store = mock(SelfRunStore.class);
    final SelfRunWorker worker = mock(SelfRunWorker.class);
    final ProblemEntity problem = new ProblemEntity();
    final SelfRunController.Request request = new SelfRunController.Request(Language.CPP17, "source", "", "request");

    SelfRunController controller(Executor executor) {
        return new SelfRunController(new SelfRunService(users, problems, visibility, store, worker,
                executor, new JudgeProperties(), new JudgeServiceProperties()));
    }

    @BeforeEach
    void visibleProblem() {
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(42L, "student", "", UserRole.STUDENT));
        problem.setProblemKey("sum");
        problem.setId(1L);
        problem.setTimeLimitMs(1000L);
        problem.setMemoryLimitMb(256L);
        when(problems.getProblemEntity("sum")).thenReturn(problem);
        when(problems.isPublished(problem)).thenReturn(true);
        when(problems.hasActiveReferenceSolution(1L)).thenReturn(true);
        when(problems.supports(problem, Language.CPP17)).thenReturn(true);
    }

    @Test
    void pythonUsesDoubleTheConfiguredLimitsAtTheMaximumProblemSize() {
        problem.setTimeLimitMs(60_000L);
        problem.setMemoryLimitMb(2048L);
        when(problems.supports(problem, Language.PYTHON3)).thenReturn(true);
        when(store.admit(eq(42L), eq("sum"), eq("request"), anyString(), anyString()))
                .thenAnswer(call -> call.getArgument(4));
        var python = new SelfRunController.Request(Language.PYTHON3, "print(1)", "", "request");
        String runId = controller(Runnable::run).create("sum", python).getData().runId();
        verify(worker).execute(runId, Language.PYTHON3, "print(1)", "", 120_000L, 4096L);
    }

    @Test
    void replayReturnsOriginalRunWithoutDispatch() {
        when(store.admit(eq(42L), eq("sum"), eq("request"), anyString(), anyString())).thenReturn("original");
        assertThat(controller(Runnable::run).create("sum", request).getData().runId()).isEqualTo("original");
        verifyNoInteractions(worker);
    }

    @Test
    void busyExecutorReturnsPollableTerminalResult() {
        when(store.admit(eq(42L), eq("sum"), eq("request"), anyString(), anyString()))
                .thenAnswer(call -> call.getArgument(4));
        String runId = controller(work -> { throw new RejectedExecutionException(); })
                .create("sum", request).getData().runId();
        verify(store).finish(42L, "sum", runId, new SelfRunResult(runId, "BUSY", "", "", "", null, null));
        verifyNoInteractions(worker);
    }

    @Test
    void hiddenProblemIsDeniedBeforeReceiptOrResultLookup() {
        doThrow(new BusinessException(404, "PROBLEM_NOT_FOUND")).when(visibility).requireVisibleToStudent(problem);
        var controller = controller(Runnable::run);
        assertThatThrownBy(() -> controller.create("sum", request)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.get("sum", "42")).isInstanceOf(BusinessException.class);
        verifyNoInteractions(store, worker);
    }

    @Test
    void teacherCanRunOnTheirLibraryDraft() {
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(51L, "teacher", "", UserRole.TEACHER));
        when(problems.isPublished(problem)).thenReturn(false);
        when(problems.hasActiveReferenceSolution(1L)).thenReturn(false);
        when(store.admit(eq(51L), eq("sum"), eq("request"), anyString(), anyString())).thenAnswer(call -> call.getArgument(4));
        var result = controller(Runnable::run).create("sum", request).getData();
        verify(worker).execute(result.runId(), Language.CPP17, "source", "", 1000, 256);
    }

    @Test
    void expiredSessionCannotCreateOrRead() {
        when(users.requireCurrentUser()).thenThrow(new BusinessException(401, "UNAUTHORIZED"));
        var controller = controller(Runnable::run);
        assertThat(catchThrowableOfType(() -> controller.create("sum", request), BusinessException.class).getCode())
                .isEqualTo(401);
        assertThat(catchThrowableOfType(() -> controller.get("sum", java.util.UUID.randomUUID().toString()),
                BusinessException.class).getCode()).isEqualTo(401);
        verifyNoInteractions(store, worker);
    }

    @Test
    void archivedProblemDeniesRunAndResultEvenToTeacher() {
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(51L, "teacher", "", UserRole.TEACHER));
        problem.setArchived(true);
        var controller = controller(Runnable::run);
        assertThat(catchThrowableOfType(() -> controller.create("sum", request), BusinessException.class).getCode())
                .isEqualTo(404);
        assertThat(catchThrowableOfType(() -> controller.get("sum", java.util.UUID.randomUUID().toString()),
                BusinessException.class).getCode()).isEqualTo(404);
        verifyNoInteractions(store, worker);
    }

    @Test
    void stdinLimitCountsUtf8Bytes() {
        var oversized = new SelfRunController.Request(Language.CPP17, "source", "汉".repeat(349526), "request");
        assertThatThrownBy(() -> controller(Runnable::run).create("sum", oversized)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(store, worker);
    }
}
