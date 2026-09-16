package com.example.pojo.dto;

import com.example.pojo.enums.ProblemDifficulty;

import java.util.List;

public record ProblemListQuery(
        String keyword,
        ProblemDifficulty difficulty,
        List<String> tagCodes,
        boolean favoriteOnly,
        boolean solvedOnly
) {
    public static ProblemListQuery empty() {
        return new ProblemListQuery("", null, List.of(), false, false);
    }

    public boolean isEmpty() {
        return (keyword == null || keyword.isBlank())
                && difficulty == null
                && (tagCodes == null || tagCodes.isEmpty())
                && !favoriteOnly
                && !solvedOnly;
    }
}
