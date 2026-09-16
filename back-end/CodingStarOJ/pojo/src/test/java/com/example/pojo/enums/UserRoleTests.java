package com.example.pojo.enums;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class UserRoleTests {

    @Test
    void rolesAreStudentAndTeacher() {
        assertThat(UserRole.values()).containsExactly(UserRole.STUDENT, UserRole.TEACHER);
    }

    @Test
    void parsesStoredColumnValues() {
        assertThat(UserRole.from("STUDENT")).isEqualTo(UserRole.STUDENT);
        assertThat(UserRole.from("TEACHER")).isEqualTo(UserRole.TEACHER);
        assertThat(UserRole.from("teacher")).isEqualTo(UserRole.TEACHER);
    }

    /**
     * Rows carrying the pre-role values must not silently resolve to a role; AuthServiceImpl
     * refuses the login instead so the data.sql migration has to run.
     */
    @Test
    void unknownOrLegacyValuesResolveToNull() {
        assertThat(UserRole.from("USER")).isNull();
        assertThat(UserRole.from("ADMIN")).isNull();
        assertThat(UserRole.from("")).isNull();
        assertThat(UserRole.from(null)).isNull();
    }
}
