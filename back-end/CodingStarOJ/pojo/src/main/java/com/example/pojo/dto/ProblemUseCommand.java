package com.example.pojo.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

/** Immutable desired contest use; contains neither programs nor testcase data. */
public record ProblemUseCommand(
        @Pattern(regexp = ProblemUseCommand.OPERATION_ID_PATTERN) @NotNull String operationId,
        @Positive long version,
        @Pattern(regexp = "DRAFT|PUBLISHED|CANCELLED") @NotNull String contestStatus,
        @NotNull LocalDateTime endAt,
        @NotNull Requirement requirement,
        boolean problemsPublic,
        @NotNull @Size(max = 200) List<@NotNull @Positive Long> problemIds) {
    public static final String OPERATION_ID_PATTERN = "[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}";
    public enum Requirement { NONE, USABLE, PUBLISHABLE }
}
