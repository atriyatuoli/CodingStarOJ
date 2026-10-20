package com.example.pojo.dto;

import com.example.pojo.enums.UserRole;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 用户注册DTO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "用户注册请求")
public class RegisterDTO {

    @Schema(description = "用户名", example = "student", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "用户名不能为空")
    @Size(min = 3, max = 20, message = "用户名长度必须在3-20之间")
    private String username;

    @Schema(description = "昵称", example = "学生")
    @Size(max = 50, message = "昵称长度不能超过50")
    private String nickname;

    @Schema(description = "密码", example = "password123", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "密码不能为空")
    @Size(min = 6, max = 50, message = "密码长度必须在6-50之间")
    private String password;

    @Schema(description = "角色（STUDENT/TEACHER）", example = "STUDENT")
    private UserRole role;

    @Schema(description = "教师邀请码（注册为教师时必填）", example = "TEACHER_INVITE_CODE")
    private String teacherInviteCode;
}
