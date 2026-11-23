package com.example.user.identity;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import com.example.pojo.entity.UserEntity;
import com.example.user.mapper.UserMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
class CoachStudentDirectoryController {
    private final UserMapper users;
    record Query(@NotEmpty @Size(max=500) List<@NotBlank @Size(max=128) String> usernames) {}
    record Student(long id, String username) {}
    record Matches(List<Student> students) {}

    @PostMapping("/internal/coach/users/students")
    Result<Matches> students(@RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller, @RequestBody @Valid Query request) {
        if (!"oj-coach".equals(caller)) throw new BusinessException(403,"COACH_DIRECTORY_FORBIDDEN");
        var rows = users.selectList(Wrappers.<UserEntity>lambdaQuery().select(UserEntity::getId,UserEntity::getUsername)
                .in(UserEntity::getUsername,request.usernames()).eq(UserEntity::getRole,"STUDENT"));
        return Result.success(new Matches(rows.stream().map(user -> new Student(user.getId(),user.getUsername())).toList()));
    }
}
