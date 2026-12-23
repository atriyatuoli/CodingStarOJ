package com.example.coach.client;

/** A decision for this operation only. Failure to obtain a decision must stop coaching. */
@FunctionalInterface
public interface AssignmentAccess {
    boolean restricted(long userId, long problemId);
}
