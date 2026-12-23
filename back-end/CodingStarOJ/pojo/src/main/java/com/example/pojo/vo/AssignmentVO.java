package com.example.pojo.vo;

import java.time.Instant;
import java.util.List;

public record AssignmentVO(long id, String title, List<String> usernames, List<Long> problemIds,
                           Instant startsAt, Instant endsAt) {}
