package com.example.problem.ai.task;

/** Attempt identity is independent of Python workflow/model-call audit counters. */
public record AiTaskClaim(String generationId, String kind, String owner, long fencingToken, int attempt) { }
