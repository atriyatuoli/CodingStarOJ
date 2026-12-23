package com.example.pojo.vo;

import java.time.Instant;
import java.util.List;

public record AssignmentStudentVO(long id, String title, Instant startsAt, Instant endsAt,
                                  List<AssignmentProblemVO> problems) {}
