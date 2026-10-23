package com.example.pojo.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record RetrySubmissionDTO(@NotNull @PositiveOrZero Long expectedRound,
                                 @NotNull @PositiveOrZero Long expectedAttempt, @NotNull UUID requestId,
                                 @NotBlank @Size(max=200) String reason) { }
