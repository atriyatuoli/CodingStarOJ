package com.example.pojo.vo;

import java.util.List;

/** Missing IDs mean confirmed absence, never a failed or incomplete lookup. */
public record UserProfileBatchVO(List<UserPublicProfileVO> profiles, List<Long> missingUserIds) {
}
