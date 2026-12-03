package com.example.pojo.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record LeaderboardRebuildDTO(@NotNull UUID requestId,@Min(0) long expectedGeneration) { }
