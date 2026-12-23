package com.example.user.controller;

import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import com.example.pojo.dto.CoachStudentQueryDTO;
import com.example.pojo.vo.CoachStudentMatchesVO;
import com.example.user.service.CoachStudentDirectoryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class CoachStudentDirectoryController {
    private final CoachStudentDirectoryService directory;

    @PostMapping("/internal/coach/users/students")
    public Result<CoachStudentMatchesVO> students(@RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller,
                                                  @RequestBody @Valid CoachStudentQueryDTO request) {
        if (!"oj-coach".equals(caller) && !"oj-assignment".equals(caller))
            throw new BusinessException(403, "COACH_DIRECTORY_FORBIDDEN");
        return Result.success(directory.findStudents(request.usernames()));
    }
}
