package com.example.pojo.vo;

/** Display facts only. The ID correlates internal results and must not enter anonymous boards. */
public record UserPublicProfileVO(Long userId, String nickname) {
}
