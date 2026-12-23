package com.example.problem.domain;

import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import jakarta.validation.constraints.Positive;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/coach/problems")
public class CoachProblemController {
    private final CoachProblemService problems;

    public record Topic(long problemId, String statement) {}

    @GetMapping("/topic")
    public Result<Topic> topic(@RequestParam String problemKey,
                                @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        requireCoach(caller);
        return Result.success(problems.topic(problemKey));
    }

    @GetMapping("/{problemId}")
    public Result<Statement> statement(@PathVariable @Positive Long problemId, @RequestParam @Positive Long userId,
                                        @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        requireCoach(caller);
        return Result.success(problems.statement(problemId));
    }

    private void requireCoach(String caller) {
        if (!"oj-coach".equals(caller)) throw new BusinessException(403, "COACH_ACCESS_DENIED");
    }

    @PostMapping("/{problemId}/verify")
    public Result<Verification> verify(@PathVariable @Positive Long problemId, @RequestBody @Valid Candidate candidate,
                                        @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        requireCoach(caller);
        return Result.success(problems.verify(problemId, candidate));
    }

    public record Candidate(@NotNull java.util.UUID taskId, @NotNull @Positive Long submissionId, @NotNull @Positive Long userId,
                            @NotNull @Size(max=1024) String input) {
        @Override public String toString() { return "Candidate[submissionId=" + submissionId + "]"; }
    }

    public record Verification(String actualOutput, String expectedOutput, boolean verified, String message) {
        @Override public String toString() { return "Verification[verified=" + verified + "]"; }
    }

    public record Statement(String statement, String distanceVersion) {
        @Override public String toString() { return "Statement"; }
    }

    @PostMapping("/assignment-targets")
    public Result<AssignmentTargets> assignmentTargets(@RequestBody @Valid ProblemIds ids, @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        if (!"oj-assignment".equals(caller)) requireCoach(caller);
        var visible = problems.assignmentTargets(ids.problemIds());
        return Result.success(new AssignmentTargets(visible.stream().map(AssignmentProblem::id).toList(), visible));
    }

    public record ProblemIds(@NotNull @Size(min=1,max=500) List<@NotNull @Positive Long> problemIds) { }
    public record AssignmentProblem(long id, String problemKey, String title) { }
    public record AssignmentTargets(List<Long> problemIds, List<AssignmentProblem> problems) { }
}
