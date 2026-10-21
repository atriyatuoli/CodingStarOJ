package com.example.user.identity;

import com.example.common.exception.BusinessException;
import com.example.common.result.Result;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.pojo.vo.CurrentUserVO;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Service-only permission facts, separate from the display-only public profile contract. */
@RestController
@RequiredArgsConstructor
public class UserIdentityController {
    private final UserIdentityDirectory identities;

    @GetMapping("/internal/v1/users/{userId}/identity")
    public Result<CurrentUserVO> identity(@PathVariable @Positive Long userId) {
        var user = identities.findIdentity(userId);
        if (user == null) throw new BusinessException(404, "USER_NOT_FOUND");
        return Result.success(new CurrentUserVO(user.userId(), user.username(), user.nickname(), user.role()));
    }
}
