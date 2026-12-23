package com.example.assignment.service;

import com.example.pojo.dto.AssignmentEditDTO;
import com.example.pojo.vo.AssignmentStudentVO;
import com.example.pojo.vo.AssignmentVO;

import java.util.List;

public interface AssignmentService {
    List<AssignmentVO> list(long teacherId);
    AssignmentVO create(long teacherId, AssignmentEditDTO edit);
    AssignmentVO update(long teacherId, long id, AssignmentEditDTO edit);
    void delete(long teacherId, long id);

    List<AssignmentStudentVO> forStudent(long studentId);
    boolean restricted(long studentId, long problemId);
}
