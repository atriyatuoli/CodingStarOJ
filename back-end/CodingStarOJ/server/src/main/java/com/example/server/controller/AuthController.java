package com.example.server.controller;

import com.example.common.result.Result;
import com.example.pojo.dto.LoginDTO;
import com.example.pojo.dto.RegisterDTO;
import com.example.pojo.vo.CurrentUserVO;
import com.example.server.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {
    private final AuthService authService;

    @PostMapping("/register")
    public Result<CurrentUserVO> register(@RequestBody RegisterDTO request, HttpServletRequest httpRequest) {
        return Result.success(authService.register(request, httpRequest));
    }

    @PostMapping("/login")
    public Result<CurrentUserVO> login(@RequestBody LoginDTO request, HttpServletRequest httpRequest) {
        return Result.success(authService.login(request, httpRequest));
    }

    @PostMapping("/logout")
    public Result<Void> logout(HttpServletRequest httpRequest) {
        authService.logout(httpRequest);
        return Result.success();
    }

    @GetMapping("/me")
    public Result<CurrentUserVO> me() {
        return Result.success(authService.currentUser());
    }
}
