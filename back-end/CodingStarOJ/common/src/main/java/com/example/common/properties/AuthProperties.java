package com.example.common.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 认证配置属性
 * 符合阿里巴巴开发手册：配置类统一使用@Data注解
 *
 * @author CodingStarOJ
 */
@Data
@Component
@ConfigurationProperties(prefix = "auth")
public class AuthProperties {
    /**
     * 教师注册邀请码，为空则禁用教师自助注册
     */
    private String teacherInviteCode = "";

    /**
     * 密码最小长度
     */
    private int minPasswordLength = 6;

    /**
     * 密码最大长度
     */
    private int maxPasswordLength = 128;

    /**
     * 会话超时时间（分钟）
     */
    private int sessionTimeoutMinutes = 720;

    /**
     * 单个用户名连续登录失败次数上限
     */
    private int maxLoginFailures = 5;

    /**
     * 单个IP连续登录失败次数上限，0表示禁用IP限制
     */
    private int maxLoginFailuresPerIp = 30;

    /**
     * 登录锁定时长（分钟）
     */
    private int loginLockoutMinutes = 15;
}
