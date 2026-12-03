package com.example.pojo.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.time.LocalDateTime;

/** Internal input. All identity/time fields are produced by the trusted submission service. */
public record ContestAdmissionDTO(@NotNull @Positive Long problemId, @NotNull @Positive Long userId,
                                  @NotNull Boolean teacher, @NotNull LocalDateTime receivedAt) {
}
