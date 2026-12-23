package com.example.pojo.dto;

import java.time.Instant;
import java.util.List;

public record AssignmentEditDTO(String title, List<String> usernames, List<Long> problemIds,
                                Instant startsAt, Instant endsAt) {}
