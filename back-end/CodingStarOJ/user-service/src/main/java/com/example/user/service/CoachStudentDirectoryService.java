package com.example.user.service;

import com.example.pojo.vo.CoachStudentMatchesVO;
import java.util.List;

public interface CoachStudentDirectoryService {
    CoachStudentMatchesVO findStudents(List<String> usernames);
}
