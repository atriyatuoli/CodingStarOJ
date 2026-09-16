package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.UserRole;

@Getter
@Setter
public class CurrentUserVO {
    private Long userId;
    private String username;
    private String nickname;
    private UserRole role;

    public CurrentUserVO() {
    }

    public CurrentUserVO(Long userId, String username, String nickname, UserRole role) {
        this.userId = userId;
        this.username = username;
        this.nickname = nickname;
        this.role = role;
    }

}
