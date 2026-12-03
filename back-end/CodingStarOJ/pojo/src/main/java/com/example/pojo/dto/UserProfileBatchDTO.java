package com.example.pojo.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

/** Bounded internal request; duplicate IDs are returned only once. */
public record UserProfileBatchDTO(
        @NotNull @Size(max = MAX_USER_IDS) List<@NotNull @Positive Long> userIds) {
    public static final int MAX_USER_IDS = 200;
}
