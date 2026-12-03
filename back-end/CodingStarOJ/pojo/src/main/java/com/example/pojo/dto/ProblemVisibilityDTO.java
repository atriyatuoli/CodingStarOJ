package com.example.pojo.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

public record ProblemVisibilityDTO(@NotNull @Size(max = 500) List<@NotNull @Positive Long> problemIds) {
    public static final int MAX_PROBLEM_IDS = 500;
}
