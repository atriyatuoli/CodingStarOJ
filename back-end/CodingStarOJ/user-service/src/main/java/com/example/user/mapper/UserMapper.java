package com.example.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.pojo.entity.UserEntity;
import com.example.pojo.enums.UserRole;
import java.util.List;

public interface UserMapper extends BaseMapper<UserEntity> {
    default List<UserEntity> selectStudentsByUsername(List<String> usernames) {
        if (usernames.isEmpty()) return List.of();
        return selectList(Wrappers.<UserEntity>lambdaQuery()
                .select(UserEntity::getId, UserEntity::getUsername)
                .in(UserEntity::getUsername, usernames)
                .eq(UserEntity::getRole, UserRole.STUDENT.name()));
    }
}
