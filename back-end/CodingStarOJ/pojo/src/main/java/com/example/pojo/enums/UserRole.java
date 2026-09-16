package com.example.pojo.enums;

public enum UserRole {
    STUDENT,
    TEACHER;

    public static UserRole from(String value) {
        if (value == null) return null;
        for (UserRole role : values()) {
            if (role.name().equalsIgnoreCase(value)) return role;
        }
        return null;
    }
}
