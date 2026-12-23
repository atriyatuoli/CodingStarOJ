package com.example.user.service.impl;

import com.example.pojo.vo.CoachStudentMatchesVO;
import com.example.pojo.vo.CoachStudentVO;
import com.example.user.mapper.UserMapper;
import com.example.user.service.CoachStudentDirectoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CoachStudentDirectoryServiceImpl implements CoachStudentDirectoryService {
    private final UserMapper users;

    @Override
    public CoachStudentMatchesVO findStudents(List<String> usernames) {
        var names = usernames.stream().distinct().toList();
        var matches = users.selectStudentsByUsername(names).stream()
                .map(user -> new CoachStudentVO(user.getId(), user.getUsername()))
                .toList();
        return new CoachStudentMatchesVO(matches);
    }
}
