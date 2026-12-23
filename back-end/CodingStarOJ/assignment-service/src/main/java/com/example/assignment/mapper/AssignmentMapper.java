package com.example.assignment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.AssignmentEntity;
import com.example.pojo.entity.AssignmentStudentEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface AssignmentMapper extends BaseMapper<AssignmentEntity> {
    List<AssignmentEntity> findOwned(@Param("owner") long owner, @Param("id") Long id);
    List<AssignmentStudentEntity> findRoster(@Param("owner") long owner, @Param("id") Long id);
    List<AssignmentEntity> findStarted(@Param("student") long student, @Param("now") long now);
    boolean restricted(@Param("student") long student, @Param("problem") long problem, @Param("now") long now);

    Long lockOwned(@Param("owner") long owner, @Param("id") long id);
    int updateDetails(AssignmentEntity assignment);
    void insertRoster(@Param("students") List<AssignmentStudentEntity> students);
    void insertProblems(@Param("id") long id, @Param("problems") List<Long> problems);
    void clearRoster(@Param("id") long id);
    void clearProblems(@Param("id") long id);
    void insertAudit(@Param("assignment") AssignmentEntity assignment, @Param("operation") String operation,
                     @Param("recordedAt") long recordedAt, @Param("students") String students,
                     @Param("problems") String problems);
}
