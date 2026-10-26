package com.example.pojo.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** Authenticated actor forwarded by the trusted contest service after its own admission check. */
public record ProblemPageViewerDTO(@NotNull @Positive Long userId, boolean teacher) {
}
