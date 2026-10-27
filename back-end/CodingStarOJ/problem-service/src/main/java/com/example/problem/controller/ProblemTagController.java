package com.example.problem.controller;

import com.example.common.result.Result;
import com.example.pojo.vo.ProblemTagVO;
import com.example.problem.service.ProblemTagCatalogService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/problem-tags")
@RequiredArgsConstructor
public class ProblemTagController {
    private final ProblemTagCatalogService tagCatalogService;

    @GetMapping
    public Result<List<ProblemTagVO>> list(@RequestParam(required = false) String category) {
        return Result.success(tagCatalogService.toViews(tagCatalogService.listActive().stream()
                .filter(tag -> category == null || category.isBlank() || tag.getCategory().equalsIgnoreCase(category.trim()))
                .toList()));
    }
}
