package com.example.contest.domain;

import com.example.common.result.Result;
import com.example.pojo.dto.ContestAdmissionDTO;
import com.example.pojo.dto.ProblemVisibilityDTO;
import com.example.pojo.vo.ContestAdmissionVO;
import com.example.pojo.vo.ContestScoringContextVO;
import com.example.pojo.vo.ProblemVisibilityVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/internal/v1/contests")
@RequiredArgsConstructor
public class ContestFactsController {
    // Explicitly use the local provider: selecting HTTP for consumers must never recurse here.
    private final LocalContestFactsDirectory facts;

    @PostMapping("/{contestId}/admission")
    public Result<ContestAdmissionVO> admit(@PathVariable @Positive Long contestId,
                                           @RequestBody @Valid ContestAdmissionDTO request) {
        return Result.success(facts.admit(contestId, request));
    }

    @PostMapping("/problems/visibility")
    public Result<ProblemVisibilityVO> visibility(@RequestBody @Valid ProblemVisibilityDTO request) {
        return Result.success(new ProblemVisibilityVO(facts.hiddenProblemIds(request.problemIds())));
    }

    @GetMapping("/problems/{problemId}/protection")
    public Result<List<Long>> protection(@PathVariable @Positive Long problemId) {
        return Result.success(facts.protectingContestIds(problemId));
    }

    @GetMapping("/problems/{problemId}/affected")
    public Result<List<Long>> affected(@PathVariable @Positive Long problemId) {
        return Result.success(facts.affectedContestIds(problemId));
    }

    @GetMapping("/{contestId}/problems/{problemId}/scoring")
    public Result<ContestScoringContextVO> scoring(@PathVariable @Positive Long contestId,
                                                @PathVariable @Positive Long problemId) {
        return Result.success(facts.scoringContext(contestId, problemId));
    }
}
