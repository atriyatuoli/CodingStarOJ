package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.UserRole;

@Getter
@Setter
public class RegisterDTO {
    private String username;
    private String nickname;
    private String password;
    private UserRole role;
    private String teacherInviteCode;

}
