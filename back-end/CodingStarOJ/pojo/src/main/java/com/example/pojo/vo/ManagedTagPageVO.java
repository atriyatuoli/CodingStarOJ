package com.example.pojo.vo;

import java.util.List;
import java.util.Map;

public record ManagedTagPageVO(List<ManagedProblemTagVO> items, int page, int pageSize, long total,
                               Map<String, Long> categoryCounts) {}
