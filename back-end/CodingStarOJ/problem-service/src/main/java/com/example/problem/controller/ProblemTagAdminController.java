package com.example.problem.controller;

import com.example.common.result.Result;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.enums.UserRole;
import com.example.problem.service.ProblemTagAdminService;
import com.example.pojo.vo.ManagedTagPageVO;
import com.example.pojo.dto.ProblemTagDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/problem-tags/manage")
@RequireRole(UserRole.TEACHER)
@RequiredArgsConstructor
public class ProblemTagAdminController {
    private final ProblemTagAdminService service;

    public record CategoryInput(String displayName) {}

    @GetMapping("/categories")
    public Result<List<String>> categories() {
        return Result.success(service.customCategories());
    }

    @PostMapping("/categories")
    public Result<Void> createCategory(@RequestBody CategoryInput input) {
        service.createCategory(input.displayName());
        return Result.success();
    }

    @GetMapping
    public Result<ManagedTagPageVO> list(@RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "20") int pageSize,
                                         @RequestParam(defaultValue = "") String keyword,
                                         @RequestParam(defaultValue = "") String category,
                                         @RequestParam(required = false) Boolean active) {
        return Result.success(service.list(page, pageSize, keyword, category, active));
    }

    @PostMapping
    public Result<String> create(@RequestBody ProblemTagDTO input) {
        return Result.success(service.create(input));
    }

    @PutMapping("/{code}")
    public Result<Void> edit(@PathVariable("code") String code, @RequestBody ProblemTagDTO input) {
        service.edit(code, input);
        return Result.success();
    }

    @PutMapping("/{code}/active")
    public Result<Void> setActive(@PathVariable("code") String code, @RequestParam("active") boolean active) {
        service.setActive(code, active);
        return Result.success();
    }
}
