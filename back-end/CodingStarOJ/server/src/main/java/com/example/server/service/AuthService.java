package com.example.server.service;

import com.example.pojo.dto.LoginDTO;
import com.example.pojo.dto.RegisterDTO;
import com.example.pojo.vo.CurrentUserVO;
import jakarta.servlet.http.HttpServletRequest;

public interface AuthService {
    CurrentUserVO register(RegisterDTO request, HttpServletRequest httpRequest);
    CurrentUserVO login(LoginDTO request, HttpServletRequest httpRequest);
    void logout(HttpServletRequest httpRequest);
    CurrentUserVO currentUser();
}
