package com.example.problem.controller;

import com.example.common.result.Result;
import com.example.pojo.dto.SaveProblemSolutionDTO;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ProblemSolutionVO;
import com.example.common.web.auth.RequireRole;
import com.example.problem.service.ProblemSolutionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/problems/{problemKey}/solutions")
@RequireRole(UserRole.TEACHER)
@RequiredArgsConstructor
public class ProblemSolutionController {
    private final ProblemSolutionService solutionService;

    @GetMapping
    public Result<List<ProblemSolutionVO>> list(@PathVariable("problemKey") String problemKey) {
        return Result.success(solutionService.list(problemKey));
    }

    @PostMapping
    public org.springframework.http.ResponseEntity<Result<ProblemSolutionVO>> save(
            @PathVariable("problemKey") String problemKey,
            @RequestBody SaveProblemSolutionDTO request
    ) {
        var result=solutionService.save(problemKey,request);
        return org.springframework.http.ResponseEntity.status(result.getOperation()!=null && !result.getOperation().effective() ? 202 : 200)
                .body(Result.success(result));
    }
}
