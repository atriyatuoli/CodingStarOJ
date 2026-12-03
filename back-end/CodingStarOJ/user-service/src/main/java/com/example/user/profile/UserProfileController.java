package com.example.user.profile;

import com.example.common.result.Result;
import com.example.common.user.UserProfileDirectory;
import com.example.pojo.dto.UserProfileBatchDTO;
import com.example.pojo.vo.UserProfileBatchVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated by InternalApiFilter, and never routed through the public gateway. */
@RestController
@RequiredArgsConstructor
public class UserProfileController {
    private final UserProfileDirectory profiles;

    @PostMapping("/internal/v1/users/profiles/batch")
    public Result<UserProfileBatchVO> findPublicProfiles(@Valid @RequestBody UserProfileBatchDTO request) {
        return Result.success(profiles.findPublicProfiles(request.userIds()));
    }
}
