package com.example.problem.domain;

import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import com.example.pojo.dto.ProblemPageViewerDTO;
import com.example.pojo.dto.ProblemVisibilityDTO;
import com.example.pojo.vo.ProblemCatalogEntryVO;
import com.example.pojo.vo.ProblemDetailVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/internal/v1/problem-catalog")
@RequiredArgsConstructor
public class ProblemCatalogController {
    // Selecting an HTTP consumer must never replace this local endpoint provider.
    private final LocalProblemCatalogDirectory catalog;

    @PostMapping("/summaries")
    public Result<List<ProblemCatalogEntryVO>> summaries(
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller,
            @RequestBody @Valid ProblemVisibilityDTO request) {
        requireContest(caller);
        return Result.success(catalog.summaries(request.problemIds()));
    }

    @PostMapping("/{problemKey}/page")
    public Result<ProblemDetailVO> page(
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller,
            @PathVariable @Size(max = 64) @Pattern(regexp = "(?:P[0-9]{5}|[a-z0-9]+(?:-[a-z0-9]+)*)") String problemKey,
            @RequestBody @Valid ProblemPageViewerDTO viewer) {
        requireContest(caller);
        return Result.success(catalog.contestPage(problemKey, viewer));
    }

    private void requireContest(String caller) {
        if (!Set.of("oj-core", "oj-contest").contains(caller)) {
            throw new BusinessException(403, "PROBLEM_CATALOG_FORBIDDEN");
        }
    }
}
