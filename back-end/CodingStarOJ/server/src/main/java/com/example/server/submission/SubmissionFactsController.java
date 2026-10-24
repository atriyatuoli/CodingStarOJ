package com.example.server.submission;

import com.example.common.result.Result;
import com.example.pojo.submission.SubmissionFacts;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/v1/submissions/facts")
@RequiredArgsConstructor
public class SubmissionFactsController {
    // Always select the owner, even when consumers select the HTTP adapter.
    private final LocalSubmissionFactsDirectory facts;

    @PostMapping("/solved")
    public Result<SubmissionFacts.Solved> solved(@RequestBody @Valid SubmissionFacts.SolvedQuery query) {
        return Result.success(new SubmissionFacts.Solved(query.userId(), query.problemIds(),
                facts.solvedProblemIds(query.userId(), query.problemIds())));
    }

    @PostMapping("/contest")
    public Result<SubmissionFacts.ContestPage> contest(@RequestBody @Valid SubmissionFacts.ContestQuery query) {
        return Result.success(facts.page(query));
    }

    @PostMapping("/wrong-samples")
    public Result<SubmissionFacts.WrongSamples> wrongSamples(@RequestBody @Valid SubmissionFacts.WrongQuery query,
            @RequestHeader(com.example.common.http.ServiceHeaders.INTERNAL_CALLER) String caller) {
        if (!java.util.Set.of("oj-core", "oj-problem").contains(caller)) {
            throw new com.example.common.exception.BusinessException(403, "WRONG_SAMPLE_ACCESS_DENIED");
        }
        return Result.success(new SubmissionFacts.WrongSamples(query.problemId(), query.limit(), true,
                facts.wrongSamples(query.problemId(), query.limit())));
    }

    @PostMapping("/summaries")
    public Result<SubmissionFacts.Summaries> summaries(@RequestBody @Valid SubmissionFacts.IdsQuery query) {
        return Result.success(facts.summaries(query.submissionIds()));
    }
}
